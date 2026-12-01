import assert from "node:assert/strict";
import test from "node:test";
import {
    ApiError, countReviewedFields, createApi, matchOcrIngredients, matchOcrPurchaseUnit, purchaseUnits, ReceiptWorkflow
} from "../../main/resources/static/bill-receipt/workflow.mjs";

const image = new File(["fixture"], "bill.png", {type: "image/png"});
const draft = {
    supplierId: null, paymentMode: "PAID", fund: "CASH",
    lines: [{ingredientId: "coffee", rawName: "Cà phê", purchaseUnit: "kg", quantity: 2, unitPrice: 40000}]
};
const receipt = {data: {receiptId: "receipt-1", version: 1, status: "DRAFT"}, etag: '"receipt-1:1"'};

test("counts changes and added or deleted rows without including the original field values", () => {
    const baseline = new Map([["row1", ["Tên", "kg", 1, 200]], ["removed", ["Tên", "g", 1, 2]]]);
    const reviewed = new Map([["row1", ["Tên", "kg", 2, 200]], ["added", ["Tên mới", "g", 2, 3]]]);
    assert.deepEqual(countReviewedFields(baseline, reviewed), {reviewedFields: 12, correctedFields: 9});
});

test("allows manual drafts without an OCR call or attachment", async () => {
    let calls = 0;
    const workflow = new ReceiptWorkflow(async (path, request) => {
        calls += 1;
        assert.equal(path, "/api/v1/stock-receipts");
        assert.equal(request.json.invoiceImageUrl, null);
        assert.equal(request.headers["Idempotency-Key"], "manual-key");
        return receipt;
    }, () => "manual-key");

    assert.equal(await workflow.save(null, draft), receipt);
    assert.equal(calls, 1);
});

test("preselects a unique exact ingredient by name or code and keeps alternatives", async () => {
    const exact = {ingredientId: "milk", name: "Sữa tươi", ingredientCode: "MILK", isActive: true};
    const alternative = {...exact, ingredientId: "other", name: "Sữa tươi ít đường", ingredientCode: "MILK_LT"};
    const queries = [];
    const [first, repeat, byCode] = await matchOcrIngredients(
        [{rawName: " SỮA  TƯƠI "}, {rawName: "Sữa tươi"}, {rawName: "MILK"}],
        async query => {
            queries.push(query);
            return [exact, alternative, {...exact, isActive: false}, {...exact, kind: "SEMI_FINISHED"}];
        }
    );
    assert.deepEqual(queries, ["sữa tươi", "milk"]);
    assert.deepEqual(first, {selected: exact, candidates: [exact, alternative]});
    assert.deepEqual(repeat, first);
    assert.equal(byCode.selected, exact);
});

test("keeps ambiguous, partial, capped, missing or failed ingredient lookups open for review", async () => {
    const item = {ingredientId: "milk", name: "Sữa tươi", ingredientCode: "MILK", isActive: true};
    const lookups = {
        "sữa tươi": [item, {...item, ingredientId: "other"}],
        "sữa": [item],
        "milk": Array.from({length: 20}, (_, index) => index === 0 ? item : {
            ...item, ingredientId: String(index), ingredientCode: String(index)
        })
    };
    const lines = ["Sữa tươi", "sữa", "milk", "", "offline"].map(rawName => ({rawName}));
    const [ambiguous, partial, capped, missing, failed] = await matchOcrIngredients(lines, async query => {
        if (query === "offline") {
            throw new Error("lookup failed");
        }
        return lookups[query];
    });
    assert.deepEqual([ambiguous, partial, capped, missing, failed].map(result => result.selected),
        [null, null, null, null, null]);
    assert.equal(ambiguous.candidates.length, 2);
    assert.deepEqual(partial.candidates, [item]);
    assert.equal(failed.lookupFailed, true);
});

test("preselects only units configured for the chosen ingredient", () => {
    const ingredient = {baseUnit: "hộp", units: [{unitName: "thùng", factorToBase: 12}]};
    assert.equal(matchOcrPurchaseUnit(ingredient, {purchaseUnit: " THÙNG "}), "thùng");
    assert.equal(matchOcrPurchaseUnit(ingredient, {purchaseUnit: "th.", normalizedUnit: "thùng"}), "thùng");
    assert.equal(matchOcrPurchaseUnit(ingredient, {purchaseUnit: "lốc"}), "");
    assert.equal(matchOcrPurchaseUnit(ingredient, {}), "");
});

test("uploads a multipart attachment, then repeats the exact draft after a lost response", async () => {
    const calls = [];
    const workflow = new ReceiptWorkflow(async (path, request) => {
        calls.push({path, request});
        if (calls.length === 1) {
            assert.equal(request.form.get("file").name, "bill.png");
            return {data: {invoiceImageUrl: "/api/v1/inventory/attachments/1"}};
        }
        if (calls.length === 2) {
            throw new TypeError("connection lost");
        }
        return receipt;
    }, () => "create-key");

    await assert.rejects(workflow.save(image, draft), /connection lost/);
    const edited = structuredClone(draft);
    edited.lines[0].quantity = 3;
    assert.equal(await workflow.save(image, edited), receipt);
    assert.deepEqual(calls.map(call => call.path), [
        "/api/v1/inventory/attachments", "/api/v1/stock-receipts", "/api/v1/stock-receipts"
    ]);
    assert.deepEqual(calls[1].request, calls[2].request);
    assert.equal(calls[2].request.headers["Idempotency-Key"], "create-key");
    assert.equal(calls[2].request.json.lines[0].quantity, 2);
    assert.equal(calls[2].request.json.invoiceImageUrl, "/api/v1/inventory/attachments/1");
});

test("allows correcting rejected draft data without uploading the same attachment again", async () => {
    const keys = ["first", "second"];
    const workflow = new ReceiptWorkflow(async (path, request) => {
        if (path.endsWith("/attachments")) {
            assert.equal(keys.length, 2);
            return {data: {invoiceImageUrl: "/api/v1/inventory/attachments/1"}};
        }
        if (request.headers["Idempotency-Key"] === "first") {
            throw new ApiError(400, "Invalid supplier");
        }
        assert.equal(request.json.supplierId, "corrected");
        return receipt;
    }, () => keys.shift());

    await assert.rejects(workflow.save(image, draft), /Invalid supplier/);
    assert.equal(workflow.pendingDraft, null);
    assert.equal(await workflow.save(image, {...draft, supplierId: "corrected"}), receipt);
    assert.equal(keys.length, 0);
});

test("keeps confirmation key on retry and blocks stale quotes until the receipt is reloaded", async () => {
    const calls = [];
    let loseResponse = true;
    const workflow = new ReceiptWorkflow(async (path, request) => {
        if (path.endsWith("/quote")) {
            return {data: {version: 2, warnings: []}};
        }
        if (path.endsWith("/confirm")) {
            calls.push(request);
            if (loseResponse) {
                loseResponse = false;
                throw new TypeError("connection lost");
            }
            return {data: {...receipt.data, status: "CONFIRMED", version: 3}, etag: '"receipt-1:3"'};
        }
        return {data: {...receipt.data, version: 2}, etag: '"receipt-1:2"'};
    }, () => "confirmation-key");

    workflow.receipt = receipt;
    await assert.rejects(workflow.quote(), {status: 412});
    await workflow.reload();
    assert.deepEqual(await workflow.quote(), {version: 2, warnings: []});
    await assert.rejects(workflow.confirm(true, null), /connection lost/);
    await workflow.confirm(false, "ignored-on-retry");
    assert.deepEqual(calls[0], calls[1]);
    assert.equal(calls[1].headers["If-Match"], '"receipt-1:2"');
    assert.equal(workflow.receipt.data.status, "CONFIRMED");
});

test("relies on fetch for multipart boundaries and passes a tenant-scoped API rejection through", async () => {
    const form = new FormData();
    form.append("file", image);
    const api = createApi(async (path, request) => {
        assert.equal(path, "/api/v1/inventory/attachments");
        assert.equal(request.headers.Authorization, "Bearer scoped-token");
        assert.equal(request.headers["Content-Type"], undefined);
        assert.equal(request.body, form);
        return Response.json({success: false, message: "Attachment not found"}, {status: 404});
    }, () => "scoped-token");

    await assert.rejects(api("/api/v1/inventory/attachments", {method: "POST", form}), {
        status: 404, message: "Attachment not found"
    });
    assert.deepEqual(purchaseUnits({
        baseUnit: "kg",
        units: [{unitName: "KG", factorToBase: 1}, {unitName: "bao", factorToBase: 25}]
    }), [{unitName: "kg", factorToBase: 1}, {unitName: "bao", factorToBase: 25}]);
});
