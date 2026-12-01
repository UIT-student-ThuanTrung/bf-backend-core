import {
    ApiError, countReviewedFields, createApi, imageForm, ingredientCandidates, matchOcrIngredients, matchOcrPurchaseUnit,
    purchaseUnits, ReceiptWorkflow
} from "./workflow.mjs";

const element = id => document.getElementById(id);
const login = element("login");
const workspace = element("workspace");
const work = element("work");
const lines = element("lines");
const imageInput = element("image");
const message = element("message");
const supplier = element("supplier");
const payment = element("payment");
const fund = element("fund");
const uuid = /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/i;

let accessToken;
let previewUrl;
let supplierPage = 0;
let quote;
let ocrBaseline = null;
const api = createApi(fetch, () => accessToken);
const workflow = new ReceiptWorkflow(api);

function show(text, failed = false) {
    message.textContent = text;
    message.toggleAttribute("data-error", failed);
}

function action(callback) {
    return async event => {
        event.preventDefault();
        if (work.disabled || element("login-fields").disabled) {
            return;
        }
        work.disabled = true;
        element("login-fields").disabled = true;
        show("Đang xử lý…");
        try {
            await callback(event);
        } catch (error) {
            show(error.message, true);
        } finally {
            work.disabled = false;
            element("login-fields").disabled = false;
            updateControls();
        }
    };
}

function updateControls() {
    const pending = Boolean(workflow.pendingDraft);
    const saved = Boolean(workflow.receipt);
    imageInput.disabled = pending || saved || Boolean(workflow.attachmentUrl);
    element("scan").disabled = imageInput.disabled;
    element("draft").querySelectorAll("input,select,button").forEach(control => {
        control.disabled = (pending || saved) && control.id !== "save";
    });
    element("save").disabled = saved;
    element("save").textContent = pending ? "Gửi lại phiếu nháp" : "Lưu phiếu nháp";
    if (!pending && !saved) {
        fund.disabled = payment.value === "DEBT";
    }
    element("confirm").disabled = !workflow.pendingConfirmation && !quote;
}

element("role").addEventListener("change", () => {
    const staff = element("role").value === "STOREKEEPER";
    element("identity-label").firstChild.textContent = staff ? "Tên đăng nhập" : "Email";
    element("credential-label").firstChild.textContent = staff ? "PIN" : "Mật khẩu";
    element("tenant-label").hidden = !staff;
    element("branch-label").hidden = !staff;
    element("tenant").required = staff;
});

login.addEventListener("submit", action(async () => {
    const staff = element("role").value === "STOREKEEPER";
    const identity = element("identity").value.trim();
    const credential = element("credential").value;
    const headers = {};
    if (staff) {
        headers["X-Tenant-Id"] = element("tenant").value.trim();
        const branch = element("branch").value.trim();
        if (branch) {
            headers["X-Branch-Id"] = branch;
        }
    }
    const {data} = await api(staff ? "/api/v1/auth/staffs/login" : "/api/v1/auth/login", {
        method: "POST", headers,
        json: staff ? {username: identity, pin: credential} : {email: identity, password: credential}
    });
    if (!data?.accessToken) {
        throw new Error("Đăng nhập chưa trả về access token.");
    }
    accessToken = data.accessToken;
    element("credential").value = "";
    login.hidden = true;
    workspace.hidden = false;
    try {
        await loadSuppliers();
        show("Chọn ảnh hóa đơn để bắt đầu.");
    } catch (error) {
        element("more-suppliers").hidden = false;
        show(error.message, true);
    }
}));

async function loadSuppliers() {
    const {data} = await api(`/api/v1/suppliers?page=${supplierPage}&size=50`);
    for (const row of data.content.filter(item => item.isActive)) {
        supplier.add(new Option(row.name, row.supplierId));
    }
    supplierPage += 1;
    element("more-suppliers").hidden = supplierPage >= data.totalPages;
}

element("more-suppliers").addEventListener("click", action(async () => {
    await loadSuppliers();
    show("Đã tải danh sách nhà cung cấp.");
}));

function selectedImage() {
    const image = imageInput.files[0];
    if (!image || !["image/png", "image/jpeg"].includes(image.type) || !image.size || image.size > 5 * 1024 * 1024) {
        throw new Error("Chọn ảnh PNG hoặc JPEG tối đa 5 MiB.");
    }
    return image;
}

imageInput.addEventListener("change", () => {
    if (previewUrl) {
        URL.revokeObjectURL(previewUrl);
    }
    const image = imageInput.files[0];
    const preview = element("preview");
    preview.hidden = !image;
    previewUrl = image ? URL.createObjectURL(image) : null;
    if (previewUrl) {
        preview.src = previewUrl;
    } else {
        preview.removeAttribute("src");
    }
    lines.replaceChildren();
    ocrBaseline = null;
    appendLine();
    supplier.value = "";
    element("summary").textContent = "";
    element("issues").replaceChildren();
});

function listMessages(target, entries) {
    target.replaceChildren(...entries.map(entry => {
        const item = document.createElement("li");
        item.textContent = entry;
        return item;
    }));
}

element("scan").addEventListener("click", action(async () => {
    const image = selectedImage();
    if (Array.from(lines.querySelectorAll(".name")).some(input => input.value) &&
        !window.confirm("Kết quả OCR mới sẽ thay thế các dòng đang rà soát. Tiếp tục?")) {
        show("Giữ nội dung đang rà soát.");
        return;
    }
    let data;
    try {
        ({data} = await api("/api/v1/ai/bill-ocr", {method: "POST", form: imageForm(image)}));
    } catch (error) {
        const reason = {
            OCR_DISABLED: "OCR chưa được bật cho cửa hàng này.",
            OCR_TENANT_LIMIT: "Cửa hàng đã dùng hết lượt OCR hôm nay.",
            OCR_QUOTA_UNAVAILABLE: "Tạm thời không kiểm tra được hạn mức OCR."
        }[error.code] ?? error.message;
        throw new Error(`${reason} Bạn có thể nhập các dòng hóa đơn thủ công.`);
    }
    if (data.lines.length > 200) {
        throw new Error("Hóa đơn vượt giới hạn 200 dòng của một phiếu nhập.");
    }
    const fields = [data.supplierName, data.invoiceNumber, data.invoiceDate];
    if (data.totalAmount != null) {
        fields.push(`Tổng OCR ${formatMoney(data.totalAmount)}`);
    }
    element("summary").textContent = fields.filter(Boolean).join(" · ");
    listMessages(element("issues"), data.issues.map(issue =>
        `${issue.lineIndex == null ? "" : `Dòng ${issue.lineIndex + 1} · `}${issue.message}`));
    const suggestions = await matchOcrIngredients(data.lines, lookupIngredients);
    lines.replaceChildren();
    ocrBaseline = new Map();
    data.lines.forEach((result, index) => {
        const row = appendLine(result, suggestions[index]);
        ocrBaseline.set(row, [
            (result.rawName ?? "").trim(),
            row.querySelector(".unit").value || result.normalizedUnit || result.purchaseUnit || "",
            result.quantity ?? null,
            result.unitPrice ?? result.inferredUnitPrice ?? null
        ]);
    });
    if (!data.lines.length) {
        appendLine();
    }
    const matched = suggestions.filter(suggestion => suggestion.selected).length;
    show(data.lines.length ? `Đã ghép ${matched}/${data.lines.length} dòng. Kiểm tra kết quả và bổ sung dòng còn thiếu.` :
        "OCR chưa đọc được dòng hàng. Bạn có thể nhập thủ công.");
}));

function formatMoney(value) {
    return new Intl.NumberFormat("vi-VN", {style: "currency", currency: "VND"}).format(value);
}

function numberLines() {
    Array.from(lines.children).forEach((row, index) => {
        row.querySelector("legend").textContent = `Dòng ${index + 1}`;
    });
}

async function lookupIngredients(query) {
    const {data} = await api(`/api/v1/ingredients/lookup?${new URLSearchParams({q: query})}`);
    return data;
}

function appendLine(result = {}, suggestion = null) {
    if (lines.childElementCount >= 200) {
        return;
    }
    const row = element("line-template").content.firstElementChild.cloneNode(true);
    const field = name => row.querySelector(`.${name}`);
    const originalUnit = result.purchaseUnit;
    const inferredPrice = result.unitPrice == null ? result.inferredUnitPrice : null;
    field("name").value = result.rawName ?? "";
    field("search").value = (result.rawName ?? "").slice(0, 120);
    field("quantity").value = result.quantity ?? "";
    field("price").value = result.unitPrice ?? result.inferredUnitPrice ?? "";
    const notes = [];
    if (originalUnit) {
        notes.push(`Đơn vị OCR: ${originalUnit}`);
    }
    if (inferredPrice != null) {
        notes.push("Đơn giá do OCR suy ra, cần kiểm tra");
    }

    const ingredient = field("ingredient");
    const unit = field("unit");
    let matches = suggestion?.candidates ?? [];
    const showMatches = () => {
        ingredient.replaceChildren(new Option("Chọn nguyên liệu", ""), ...matches.map(item =>
            new Option(`${item.name} · ${item.ingredientCode}`, item.ingredientId)));
    };
    const showUnits = () => {
        const match = matches.find(item => item.ingredientId === ingredient.value);
        unit.replaceChildren(new Option("Chọn đơn vị", ""));
        if (match) {
            for (const option of purchaseUnits(match)) {
                unit.add(new Option(`${option.unitName} · ×${option.factorToBase} ${match.baseUnit}`, option.unitName));
            }
        }
    };
    showMatches();
    if (suggestion?.selected) {
        ingredient.value = suggestion.selected.ingredientId;
        showUnits();
        unit.value = matchOcrPurchaseUnit(suggestion.selected, result);
        notes.push(unit.value ? "Đã ghép nguyên liệu và đơn vị, có thể đổi lại" :
            "Đã ghép nguyên liệu, cần chọn đơn vị nhập");
    } else if (suggestion) {
        notes.push(suggestion.lookupFailed ? "Tra cứu chưa thành công, thử tìm lại" :
            matches.length ? "Kiểm tra các kết quả và chọn nguyên liệu" : "Chưa ghép được, thử tìm theo tên hoặc mã");
    }
    field("hint").textContent = notes.join(" · ");

    field("lookup").addEventListener("click", action(async () => {
        const query = field("search").value.trim();
        if (!query) {
            throw new Error("Nhập từ khóa tìm nguyên liệu.");
        }
        matches = ingredientCandidates(await lookupIngredients(query));
        showMatches();
        showUnits();
        show(matches.length ? `Tìm thấy ${matches.length} nguyên liệu. Chọn kết quả phù hợp.` :
            "Chưa tìm thấy nguyên liệu phù hợp. Thử tên, mã hoặc barcode khác.");
    }));
    ingredient.addEventListener("change", () => {
        showUnits();
        field("hint").textContent = originalUnit ? `Đơn vị OCR: ${originalUnit} · Kiểm tra đơn vị nhập` :
            "Kiểm tra đơn vị nhập";
    });
    const updatePrice = () => {
        const zero = field("price").value !== "" && field("price").valueAsNumber === 0;
        field("zero-label").hidden = !zero;
        field("zero").required = zero;
    };
    field("price").addEventListener("input", updatePrice);
    updatePrice();
    field("remove").addEventListener("click", () => {
        row.remove();
        numberLines();
    });
    lines.append(row);
    numberLines();
    return row;
}

element("add").addEventListener("click", () => appendLine());
payment.addEventListener("change", updateControls);
appendLine();

function readDraft() {
    const supplierId = supplier.value || null;
    if (payment.value === "DEBT" && !supplierId) {
        throw new Error("Chọn nhà cung cấp khi ghi nợ.");
    }
    if (!lines.childElementCount) {
        throw new Error("Thêm ít nhất một dòng nguyên liệu.");
    }
    return {
        supplierId,
        paymentMode: payment.value,
        fund: payment.value === "PAID" ? fund.value : null,
        lines: Array.from(lines.children).map((row, index) => {
            const value = name => row.querySelector(`.${name}`).value.trim();
            if (!value("name") || !value("ingredient") || !value("unit")) {
                throw new Error(`Dòng ${index + 1} thiếu tên, nguyên liệu hoặc đơn vị nhập.`);
            }
            return {
                ingredientId: value("ingredient"),
                rawName: value("name"),
                purchaseUnit: value("unit"),
                quantity: Number(value("quantity")),
                unitPrice: Number(value("price")),
                zeroPriceReason: Number(value("price")) === 0 ? value("zero") : null
            };
        })
    };
}

element("draft").addEventListener("submit", action(async () => {
    const retry = Boolean(workflow.pendingDraft);
    const draft = retry ? workflow.pendingDraft.json : readDraft();
    const image = !retry && imageInput.files.length ? selectedImage() : null;
    await workflow.save(image, draft);
    renderReceipt();
    show("Đã lưu phiếu nhập nháp.");
    if (ocrBaseline) {
        const reviewed = new Map(Array.from(lines.children, (row, index) => {
            const line = draft.lines[index];
            return [row, [line.rawName, line.purchaseUnit, line.quantity, line.unitPrice]];
        }));
        const counts = countReviewedFields(ocrBaseline, reviewed);
        void api("/api/v1/ai/bill-ocr/review", {method: "POST", json: counts}).catch(() => {});
    }
}));

function renderReceipt() {
    const {data} = workflow.receipt;
    const summary = data.lines.map(line =>
        `${line.rawName} · ${line.quantity} ${line.purchaseUnit} × ${formatMoney(line.unitPrice)}`);
    const receipt = element("receipt");
    receipt.replaceChildren(document.createTextNode(`Phiếu ${data.receiptId} · ${data.status} · v${data.version}`));
    const receiptLines = document.createElement("ul");
    listMessages(receiptLines, summary);
    element("confirmation").querySelector(".receipt-lines")?.remove();
    receiptLines.className = "receipt-lines";
    receipt.after(receiptLines);
    element("confirmation").hidden = false;
    element("quote").disabled = data.status !== "DRAFT";
    clearQuote();
}

function clearQuote() {
    quote = null;
    element("ack").checked = false;
    element("ack-label").hidden = true;
    element("approver").value = "";
    element("approval-pin").value = "";
    element("approval-reason").value = "";
    element("approval-fields").hidden = true;
    element("confirm").hidden = workflow.receipt?.data.status !== "DRAFT";
    element("confirm").textContent = workflow.pendingConfirmation ? "Gửi lại xác nhận" : "Xác nhận nhập kho";
    element("warnings").replaceChildren();
}

element("reload").addEventListener("click", action(async () => {
    await workflow.reload();
    renderReceipt();
    show("Đã tải phiên bản mới nhất. Rà soát các dòng trước khi xác nhận.");
}));

element("quote").addEventListener("click", action(async () => {
    clearQuote();
    quote = await workflow.quote();
    const names = new Map(workflow.receipt.data.lines.map(line => [line.ingredientId, line.rawName]));
    listMessages(element("warnings"), quote.warnings.map(warning =>
        `${names.get(warning.ingredientId)} · Giá thay đổi ${warning.changePercent}%${warning.approvalRequired ? " · Cần phê duyệt PIN" : ""}`));
    element("ack-label").hidden = !quote.warnings.length;
    element("approval-fields").hidden = !quote.warnings.some(warning => warning.approvalRequired);
    show(quote.warnings.length ? "Rà soát cảnh báo giá trước khi xác nhận." : "Phiếu sẵn sàng để xác nhận.");
}));

async function approvePriceVariance() {
    const approverId = element("approver").value.trim();
    const pin = element("approval-pin").value;
    const reason = element("approval-reason").value.trim();
    if (!uuid.test(approverId) || !/^\d{4}$/.test(pin) || !reason) {
        throw new Error("Nhập ID người phê duyệt, PIN 4 số và lý do chênh lệch giá.");
    }
    try {
        const {data} = await api("/api/v1/auth/receipt-approvals", {
            method: "POST",
            json: {
                approverId, pin, reason, targetId: workflow.receipt.data.receiptId,
                fingerprint: quote.fingerprint, actionType: "RECEIPT_PRICE_VARIANCE"
            }
        });
        return data.requestId;
    } finally {
        element("approval-pin").value = "";
    }
}

element("confirm").addEventListener("click", action(async () => {
    let approvalId = null;
    const acknowledged = element("ack").checked;
    if (!workflow.pendingConfirmation) {
        if (quote.warnings.length && !acknowledged) {
            throw new Error("Xác nhận đã rà soát chênh lệch giá.");
        }
        if (!element("approval-fields").hidden) {
            approvalId = await approvePriceVariance();
        }
    }
    try {
        await workflow.confirm(acknowledged, approvalId);
        renderReceipt();
        show("Đã xác nhận nhập kho.");
    } catch (error) {
        if (error instanceof ApiError && [409, 412, 428].includes(error.status)) {
            clearQuote();
            throw new Error(`${error.message} Tải lại phiếu trước khi xác nhận lại.`);
        }
        if (workflow.pendingConfirmation) {
            element("confirm").textContent = "Gửi lại xác nhận";
        }
        throw error;
    }
}));
