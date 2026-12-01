const receipts = "/api/v1/stock-receipts";

export class ApiError extends Error {
    constructor(status, message, code) {
        super(message);
        this.status = status;
        this.code = code;
    }
}

export function createApi(fetchRequest, token) {
    return async (path, {method = "GET", json, form, headers = {}} = {}) => {
        const accessToken = token();
        const response = await fetchRequest(path, {
            method,
            headers: {
                ...(accessToken ? {Authorization: `Bearer ${accessToken}`} : {}),
                ...(json !== undefined ? {"Content-Type": "application/json"} : {}),
                ...headers
            },
            body: json !== undefined ? JSON.stringify(json) : form
        });
        const result = await response.json().catch(() => null);
        if (!response.ok || result?.success !== true) {
            throw new ApiError(response.ok ? 502 : response.status,
                result?.message || `HTTP ${response.status}`, result?.errors?.code);
        }
        return {data: result.data, etag: response.headers.get("ETag")};
    };
}

export function imageForm(image) {
    const form = new FormData();
    form.append("file", image, image.name);
    return form;
}

export function purchaseUnits(ingredient) {
    return [{unitName: ingredient.baseUnit, factorToBase: 1},
        ...ingredient.units.filter(unit => unit.unitName.toLowerCase() !== ingredient.baseUnit.toLowerCase())];
}

function matchingKey(value) {
    return (value ?? "").normalize("NFC").trim().replace(/\s+/g, " ").toLocaleLowerCase("vi");
}

export function ingredientCandidates(items) {
    return items.filter(item => item.isActive && item.kind !== "SEMI_FINISHED");
}

export async function matchOcrIngredients(ocrLines, lookup) {
    const queries = ocrLines.map(line => matchingKey(line.rawName));
    const pending = Array.from(new Set(queries.filter(query => query && query.length <= 120)));
    const results = new Map();
    let next = 0;
    async function worker() {
        while (next < pending.length) {
            const query = pending[next++];
            try {
                const rows = await lookup(query);
                const candidates = ingredientCandidates(rows);
                const exact = candidates.filter(item =>
                    [matchingKey(item.name), matchingKey(item.ingredientCode)].includes(query));
                results.set(query, {candidates, selected: rows.length < 20 && exact.length === 1 ? exact[0] : null});
            } catch {
                results.set(query, {candidates: [], selected: null, lookupFailed: true});
            }
        }
    }
    await Promise.all(Array.from({length: Math.min(4, pending.length)}, worker));
    return queries.map(query => results.get(query) ?? {candidates: [], selected: null});
}

export function matchOcrPurchaseUnit(ingredient, line) {
    const units = purchaseUnits(ingredient);
    for (const value of [line.purchaseUnit, line.normalizedUnit]) {
        const key = matchingKey(value);
        if (key) {
            const exact = units.filter(unit => matchingKey(unit.unitName) === key);
            if (exact.length === 1) {
                return exact[0].unitName;
            }
        }
    }
    return "";
}

export function countReviewedFields(baseline, reviewed) {
    const keys = new Set([...baseline.keys(), ...reviewed.keys()]);
    let correctedFields = 0;
    for (const key of keys) {
        const previous = baseline.get(key);
        const current = reviewed.get(key);
        if (!previous || !current) {
            correctedFields += 4;
        } else {
            correctedFields += current.filter((value, index) => value !== previous[index]).length;
        }
    }
    return {reviewedFields: keys.size * 4, correctedFields};
}

function receiptHeaders(etag) {
    if (!etag) {
        throw new Error("Thiếu phiên bản phiếu. Tải lại phiếu trước khi tiếp tục.");
    }
    return {"If-Match": etag};
}

function canCorrect(error) {
    return error instanceof ApiError && [400, 403, 404, 409, 412, 422, 428].includes(error.status);
}

export class ReceiptWorkflow {
    constructor(api, newKey = () => crypto.randomUUID()) {
        this.api = api;
        this.newKey = newKey;
        this.attachmentUrl = null;
        this.pendingDraft = null;
        this.pendingConfirmation = null;
        this.receipt = null;
    }

    async save(image, draft) {
        if (this.receipt) {
            throw new Error("Phiếu đã được lưu.");
        }
        if (!this.pendingDraft) {
            if (image && !this.attachmentUrl) {
                const {data} = await this.api("/api/v1/inventory/attachments", {
                    method: "POST", form: imageForm(image)
                });
                this.attachmentUrl = data.invoiceImageUrl;
            }
            this.pendingDraft = {
                key: this.newKey(),
                json: {...structuredClone(draft), invoiceImageUrl: this.attachmentUrl}
            };
        }
        try {
            this.receipt = await this.api(receipts, {
                method: "POST",
                headers: {"Idempotency-Key": this.pendingDraft.key},
                json: this.pendingDraft.json
            });
            this.pendingDraft = null;
            return this.receipt;
        } catch (error) {
            if (canCorrect(error)) {
                this.pendingDraft = null;
            }
            throw error;
        }
    }

    get receiptPath() {
        return `${receipts}/${encodeURIComponent(this.receipt.data.receiptId)}`;
    }

    async reload() {
        this.receipt = await this.api(this.receiptPath);
        if (this.receipt.data.status !== "DRAFT" ||
            this.pendingConfirmation?.headers["If-Match"] !== this.receipt.etag) {
            this.pendingConfirmation = null;
        }
        return this.receipt;
    }

    async quote() {
        const {data} = await this.api(`${this.receiptPath}/quote`);
        if (data.version !== this.receipt.data.version) {
            throw new ApiError(412, "Phiếu đã thay đổi. Tải lại và rà soát nội dung phiếu.");
        }
        return data;
    }

    async confirm(acknowledgeWarnings, approvalId) {
        this.pendingConfirmation ??= {
            method: "POST",
            headers: receiptHeaders(this.receipt.etag),
            json: {confirmKey: this.newKey(), acknowledgeWarnings, approvalId}
        };
        try {
            this.receipt = await this.api(`${this.receiptPath}/confirm`, this.pendingConfirmation);
            this.pendingConfirmation = null;
            return this.receipt;
        } catch (error) {
            if (canCorrect(error)) {
                this.pendingConfirmation = null;
            }
            throw error;
        }
    }
}
