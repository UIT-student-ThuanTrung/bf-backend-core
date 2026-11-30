const receipts = "/api/v1/stock-receipts";

export class ApiError extends Error {
    constructor(status, message) {
        super(message);
        this.status = status;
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
            throw new ApiError(response.ok ? 502 : response.status, result?.message || `HTTP ${response.status}`);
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
            if (!this.attachmentUrl) {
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
