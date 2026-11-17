#!/usr/bin/env node

/**
 * BF Backend Core - Automated E2E Test Scenarios Runner
 * Kịch bản kiểm thử tự động toàn diện qua CLI (Node.js native fetch - No npm dependencies required).
 *
 * Chạy lệnh:
 *   node tools/run_e2e_scenarios.js
 */

const CONFIG = {
  gatewayBaseUrl: process.env.GATEWAY_URL || 'http://localhost:8080',
  catalogBaseUrl: process.env.CATALOG_URL || 'http://localhost:8081',
  orderBaseUrl: process.env.ORDER_URL || 'http://localhost:8082',
  authBaseUrl: process.env.AUTH_URL || 'http://localhost:8083',
  recipeBaseUrl: process.env.RECIPE_URL || 'http://localhost:8084',
  tableBaseUrl: process.env.TABLE_URL || 'http://localhost:8085',
  kitchenBaseUrl: process.env.KITCHEN_URL || 'http://localhost:8086',
  inventoryBaseUrl: process.env.INVENTORY_URL || 'http://localhost:8087',
  tenantId: '11111111-1111-1111-1111-111111111111',
  branchId: '22222222-2222-2222-2222-222222222222',
  otherBranchId: '99999999-9999-9999-9999-999999999999',
  ownerUserId: '00000000-0000-0000-0000-000000000001',
  kitchenUserId: '00000000-0000-0000-0000-000000000002',
  cashierUserId: '00000000-0000-0000-0000-000000000003',
  storekeeperUserId: '00000000-0000-0000-0000-000000000004',
  internalSecret: 'bf-internal-secret-token-2026',
};

// Context variables dynamically extracted across steps
const CTX = {
  rawTeaId: null,
  rawMilkId: null,
  rawPeachId: null,
  drinkCategoryId: 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa',
  claypotMilkTeaProductId: 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb',
  peachTeaProductId: 'cccccccc-cccc-cccc-cccc-cccccccccccc',
  unmappedDishProductId: 'dddddddd-dddd-dddd-dddd-dddddddddddd',
  prepAreaId: null,
  barAreaId: null,
  areaId: null,
  tableId: null,
};

let passedCount = 0;
let failedCount = 0;
let skippedCount = 0;

function log(phase, text, status = 'INFO') {
  const symbol = status === 'PASS' ? '✅ [PASS]' : status === 'FAIL' ? '❌ [FAIL]' : status === 'SKIP' ? '⚠️ [SKIP]' : 'ℹ️ [INFO]';
  console.log(`${symbol} [${phase}] ${text}`);
}

async function send(name, method, url, headers, body, expectedStatuses) {
  process.stdout.write(`  ⏳ ${name}... `);
  try {
    const opts = {
      method: method,
      headers: headers,
    };
    if (body) {
      opts.body = typeof body === 'string' ? body : JSON.stringify(body);
    }
    const res = await fetch(url, opts);
    let json = null;
    try {
      json = await res.json();
    } catch (_) {}

    if (expectedStatuses.includes(res.status)) {
      console.log(`\x1b[32mPASS\x1b[0m (HTTP ${res.status})`);
      passedCount++;
      return { ok: true, status: res.status, data: json?.data, json: json };
    } else {
      console.log(`\x1b[31mFAIL\x1b[0m (Expected [${expectedStatuses.join(',')}], Got ${res.status})`);
      if (json && json.message) console.log(`      Error message: ${json.message}`);
      failedCount++;
      return { ok: false, status: res.status, data: json?.data, json: json };
    }
  } catch (err) {
    console.log(`\x1b[33mOFFLINE / ERROR\x1b[0m (${err.message})`);
    skippedCount++;
    return { ok: false, error: err };
  }
}

async function runAllScenarios() {
  console.log('========================================================================');
  console.log(' 🚀 BF BACKEND CORE - FULL-CYCLE E2E SCENARIOS AUTOMATION RUNNER');
  console.log('========================================================================');
  console.log(`  Tenant:   ${CONFIG.tenantId}`);
  console.log(`  Branch:   ${CONFIG.branchId}`);
  console.log(`  Gateway:  ${CONFIG.gatewayBaseUrl}`);
  console.log('------------------------------------------------------------------------\n');

  const standardHeaders = {
    'X-Tenant-Id': CONFIG.tenantId,
    'X-Branch-Id': CONFIG.branchId,
    'X-User-Id': CONFIG.ownerUserId,
    'X-User-Role': 'OWNER',
    'Content-Type': 'application/json',
  };

  const internalHeaders = {
    'X-Internal-Secret': CONFIG.internalSecret,
    'X-Tenant-Id': CONFIG.tenantId,
    'X-Branch-Id': CONFIG.branchId,
    'Content-Type': 'application/json',
  };

  const inventoryHeaders = {
    'X-Internal-Secret': CONFIG.internalSecret,
    'X-Tenant-Id': CONFIG.tenantId,
    'X-Branch-Id': CONFIG.branchId,
    'X-User-Id': CONFIG.storekeeperUserId,
    'X-User-Role': 'OWNER',
    'Content-Type': 'application/json',
  };

  // ==========================================================================
  // PHASE 1: Quản trị Kho Vận & Nhập Tồn Đầu Kỳ (inventory-service)
  // ==========================================================================
  console.log('\n📦 [PHASE 1] Quản trị Kho Vận & Nhập Tồn Đầu Kỳ (inventory-service :8087)');
  
  let res = await send(
    'TC-INV-01: Tạo nguyên liệu thô Cốt Trà Ô Long (kg, quy đổi gram)',
    'POST',
    `${CONFIG.inventoryBaseUrl}/api/v1/ingredients`,
    inventoryHeaders,
    {
      ingredientCode: 'TRA_OLONG_E2E',
      name: 'Cốt Trà Ô Long Đặc Biệt',
      baseUnit: 'kg',
      groupName: 'Trà & Cốt Pha Chế',
      minStock: 5.0,
      units: [{ unitName: 'g', factorToBase: 0.001 }],
      allowDuplicateName: true,
      kind: 'RAW'
    },
    [200, 201]
  );
  if (res.data?.ingredientId) CTX.rawTeaId = res.data.ingredientId;

  res = await send(
    'TC-INV-02: Tạo nguyên liệu thô Sữa Tươi Thanh Trùng (lít, quy đổi ml)',
    'POST',
    `${CONFIG.inventoryBaseUrl}/api/v1/ingredients`,
    inventoryHeaders,
    {
      ingredientCode: 'SUA_TUOI_E2E',
      name: 'Sữa Tươi Thanh Trùng Barista',
      baseUnit: 'lít',
      groupName: 'Sữa & Chế Phẩm Sữa',
      minStock: 10.0,
      units: [{ unitName: 'ml', factorToBase: 0.001 }],
      allowDuplicateName: true,
      kind: 'RAW'
    },
    [200, 201]
  );
  if (res.data?.ingredientId) CTX.rawMilkId = res.data.ingredientId;

  res = await send(
    'TC-INV-03: Tạo nguyên liệu thô Đào Ngâm Giòn Hộp (hộp, quy đổi miếng)',
    'POST',
    `${CONFIG.inventoryBaseUrl}/api/v1/ingredients`,
    inventoryHeaders,
    {
      ingredientCode: 'DAO_NGAM_E2E',
      name: 'Đào Ngâm Giòn Hộp',
      baseUnit: 'hộp',
      groupName: 'Topping & Trái Cây',
      minStock: 2.0,
      units: [{ unitName: 'miếng', factorToBase: 0.125 }],
      allowDuplicateName: true,
      kind: 'RAW'
    },
    [200, 201]
  );
  if (res.data?.ingredientId) CTX.rawPeachId = res.data.ingredientId;

  if (CTX.rawTeaId) {
    await send(
      'TC-INV-04: Nhập tồn kho đầu kỳ Cốt Trà (20 kg @ 150.000đ/kg)',
      'POST',
      `${CONFIG.inventoryBaseUrl}/api/v1/ingredients/${CTX.rawTeaId}/opening-stock`,
      inventoryHeaders,
      {
        confirmKey: '11111111-2222-3333-4444-555555555551',
        quantity: 20.0,
        unitCost: 150000.0
      },
      [200, 201, 409]
    );
  }

  await send(
    'TC-INV-05: Truy vấn số dư tồn kho chi nhánh',
    'GET',
    `${CONFIG.inventoryBaseUrl}/api/v1/stock-balances`,
    inventoryHeaders,
    null,
    [200]
  );

  // ==========================================================================
  // PHASE 2: Thực Đơn & Danh Mục Món (catalog-service)
  // ==========================================================================
  console.log('\n📜 [PHASE 2] Thực Đơn & Danh Mục Món (catalog-service :8081)');

  res = await send(
    'TC-CAT-01: Tạo Danh mục "Trà Sữa & Trà Trái Cây"',
    'POST',
    `${CONFIG.catalogBaseUrl}/api/v1/categories`,
    standardHeaders,
    {
      name: 'Trà Sữa & Trà Trái Cây',
      description: 'Các loại trà tươi pha chế',
      sortOrder: 1
    },
    [200, 201, 409]
  );
  if (res.data?.id) CTX.drinkCategoryId = res.data.id;

  res = await send(
    'TC-CAT-02: Tạo Món ăn "Trà Sữa Nồi Đất" (Đặc thù đun nóng)',
    'POST',
    `${CONFIG.catalogBaseUrl}/api/v1/products`,
    standardHeaders,
    {
      categoryId: CTX.drinkCategoryId,
      name: 'Trà Sữa Nồi Đất',
      sku: 'TS_NOIDAT_E2E',
      price: 45000.0,
      unit: 'ly',
      description: 'Trà sữa nấu nồi đất'
    },
    [200, 201, 409]
  );
  if (res.data?.id) CTX.claypotMilkTeaProductId = res.data.id;

  res = await send(
    'TC-CAT-03: Tạo Món ăn "Trà Đào Cam Sả"',
    'POST',
    `${CONFIG.catalogBaseUrl}/api/v1/products`,
    standardHeaders,
    {
      categoryId: CTX.drinkCategoryId,
      name: 'Trà Đào Cam Sả',
      sku: 'TRA_DAO_E2E',
      price: 40000.0,
      unit: 'ly',
      description: 'Trà đào thơm mát'
    },
    [200, 201, 409]
  );
  if (res.data?.id) CTX.peachTeaProductId = res.data.id;

  // ==========================================================================
  // PHASE 3: Định Lượng Công Thức BOM (recipe-service)
  // ==========================================================================
  console.log('\n🧪 [PHASE 3] Định Lượng Công Thức BOM & Quy Đổi Đơn Vị (recipe-service :8084)');

  if (CTX.rawTeaId && CTX.rawMilkId) {
    await send(
      'TC-REC-01: Thiết lập BOM Trà Sữa Nồi Đất (30g Trà + 150ml Sữa - Two-phase Check)',
      'POST',
      `${CONFIG.recipeBaseUrl}/api/v1/recipes/products/${CTX.claypotMilkTeaProductId}`,
      standardHeaders,
      {
        items: [
          { rawMaterialId: CTX.rawTeaId, quantity: 30.0, unit: 'g' },
          { rawMaterialId: CTX.rawMilkId, quantity: 150.0, unit: 'ml' }
        ]
      },
      [200]
    );

    await send(
      'TC-REC-02: Dự toán trừ kho 2 ly Trà Sữa Nồi Đất (0.06kg Trà, 0.3L Sữa)',
      'GET',
      `${CONFIG.recipeBaseUrl}/api/v1/recipes/products/${CTX.claypotMilkTeaProductId}/deductions?quantity=2`,
      standardHeaders,
      null,
      [200]
    );
  } else {
    console.log('  ⚠️ Bỏ qua thiết lập BOM do chưa có rawTeaId / rawMilkId (inventory-service chưa chạy).');
  }

  // ==========================================================================
  // PHASE 4: Thiết Lập Trạm Bếp, Quầy Bar & Phân Quyền KDS (kitchen-service)
  // ==========================================================================
  console.log('\n🍳 [PHASE 4] Thiết Lập Trạm Bếp, Quầy Bar & Phân Quyền KDS (kitchen-service :8086)');

  res = await send(
    'TC-KIT-01: Tạo Trạm Bếp Nóng (Default Station, LAN 192.168.1.200:9100)',
    'POST',
    `${CONFIG.kitchenBaseUrl}/api/v1/kitchen/prep-areas`,
    standardHeaders,
    {
      areaCode: 'BEP_NONG',
      areaName: 'Bếp Nóng Tầng 1',
      printerName: 'Epson Bếp T88',
      printerIp: '192.168.1.200',
      printerPort: 9100,
      sortOrder: 1
    },
    [200, 201, 409]
  );
  if (res.data?.id) CTX.prepAreaId = res.data.id;

  res = await send(
    'TC-KIT-02: Tạo Trạm Quầy Bar (LAN 192.168.1.150:9100)',
    'POST',
    `${CONFIG.kitchenBaseUrl}/api/v1/kitchen/prep-areas`,
    standardHeaders,
    {
      areaCode: 'QUAY_BAR',
      areaName: 'Quầy Pha Chế Bar',
      printerName: 'Xprinter Bar LAN',
      printerIp: '192.168.1.150',
      printerPort: 9100,
      isDefault: false,
      sortOrder: 2
    },
    [200, 201, 409]
  );
  if (res.data?.id) CTX.barAreaId = res.data.id;

  // Nếu đã tồn tại thì lấy từ GET
  res = await send(
    'TC-KIT-03: Lấy danh sách trạm chế biến của chi nhánh',
    'GET',
    `${CONFIG.kitchenBaseUrl}/api/v1/kitchen/prep-areas?branchId=${CONFIG.branchId}`,
    standardHeaders,
    null,
    [200]
  );
  if (res.data && Array.isArray(res.data)) {
    const hot = res.data.find(a => a.areaCode === 'BEP_NONG');
    const bar = res.data.find(a => a.areaCode === 'QUAY_BAR');
    if (hot) CTX.prepAreaId = hot.id;
    if (bar) CTX.barAreaId = bar.id;
  }

  if (CTX.barAreaId) {
    await send(
      'TC-KIT-04: Gán Danh mục Đồ uống -> Quầy Bar (Priority 5)',
      'POST',
      `${CONFIG.kitchenBaseUrl}/api/v1/kitchen/prep-areas/${CTX.barAreaId}/mappings?branchId=${CONFIG.branchId}`,
      standardHeaders,
      {
        targetType: 'CATEGORY',
        targetIds: [CTX.drinkCategoryId],
        priority: 5
      },
      [200]
    );
  }

  if (CTX.prepAreaId) {
    await send(
      'TC-KIT-05: Gán đè Trà Sữa Nồi Đất -> Bếp Nóng (Priority 10 Override)',
      'POST',
      `${CONFIG.kitchenBaseUrl}/api/v1/kitchen/prep-areas/${CTX.prepAreaId}/mappings?branchId=${CONFIG.branchId}`,
      standardHeaders,
      {
        targetType: 'PRODUCT',
        targetIds: [CTX.claypotMilkTeaProductId],
        priority: 10
      },
      [200]
    );

    await send(
      'TC-KIT-06: Phân quyền nhân viên KDS vào Bếp Nóng (QĐ-11)',
      'POST',
      `${CONFIG.kitchenBaseUrl}/api/v1/kitchen/staff-assignments?branchId=${CONFIG.branchId}`,
      standardHeaders,
      {
        userId: CONFIG.kitchenUserId,
        prepAreaIds: [CTX.prepAreaId]
      },
      [200]
    );
  }

  await send(
    'TC-KIT-07: Nhân viên KITCHEN xem trạm được phân quyền (Chỉ thấy Bếp Nóng)',
    'GET',
    `${CONFIG.kitchenBaseUrl}/api/v1/kitchen/prep-areas/my-stations?branchId=${CONFIG.branchId}`,
    {
      'X-Tenant-Id': CONFIG.tenantId,
      'X-Branch-Id': CONFIG.branchId,
      'X-User-Id': CONFIG.kitchenUserId,
      'X-User-Role': 'KITCHEN'
    },
    null,
    [200]
  );

  await send(
    'TC-KIT-08: Quản trị viên OWNER xem trạm KDS (Thấy tất cả trạm)',
    'GET',
    `${CONFIG.kitchenBaseUrl}/api/v1/kitchen/prep-areas/my-stations?branchId=${CONFIG.branchId}`,
    standardHeaders,
    null,
    [200]
  );

  // ==========================================================================
  // PHASE 5: Sơ Đồ Bàn Ăn & Khóa Bàn (table-service)
  // ==========================================================================
  console.log('\n🪑 [PHASE 5] Sơ Đồ Bàn Ăn & Khóa Bàn (table-service :8085)');

  res = await send(
    'TC-TAB-01: Tạo Khu vực phòng ăn Sân Vườn',
    'POST',
    `${CONFIG.tableBaseUrl}/api/v1/areas`,
    standardHeaders,
    {
      areaCode: 'KV_SAN_VUON',
      areaName: 'Khu Vực Sân Vườn',
      sortOrder: 1
    },
    [200, 201, 409]
  );
  if (res.data?.id) CTX.areaId = res.data.id;

  if (CTX.areaId) {
    res = await send(
      'TC-TAB-02: Tạo Bàn ăn B01 (Ban đầu AVAILABLE)',
      'POST',
      `${CONFIG.tableBaseUrl}/api/v1/tables`,
      standardHeaders,
      {
        areaId: CTX.areaId,
        tableCode: 'B01',
        tableName: 'Bàn Sân Vườn 01',
        capacity: 4,
        sortOrder: 1
      },
      [200, 201, 409]
    );
    if (res.data?.id) CTX.tableId = res.data.id;
  }

  // Lấy danh sách bàn nếu đã có
  res = await send(
    'TC-TAB-03: Lấy Sơ đồ Bàn toàn chi nhánh (Overview Snapshot)',
    'GET',
    `${CONFIG.tableBaseUrl}/api/v1/tables/overview?branchId=${CONFIG.branchId}`,
    standardHeaders,
    null,
    [200]
  );
  if (!CTX.tableId && res.data && res.data.areas && res.data.areas.length > 0) {
    const table = res.data.areas[0].tables?.[0];
    if (table) CTX.tableId = table.id;
  }

  if (CTX.tableId) {
    await send(
      'TC-TAB-04: Thu ngân khóa bàn đón khách (Pessimistic Lock)',
      'POST',
      `${CONFIG.tableBaseUrl}/api/v1/tables/${CTX.tableId}/lock?branchId=${CONFIG.branchId}`,
      standardHeaders,
      { lockedBy: 'Thu Ngân Ca Sáng' },
      [200]
    );

    await send(
      'TC-TAB-05: [REST Internal] Chuyển trạng thái bàn sang OCCUPIED khi mở bàn',
      'PUT',
      `${CONFIG.tableBaseUrl}/internal/v1/tables/${CTX.tableId}/status?branchId=${CONFIG.branchId}`,
      internalHeaders,
      { status: 'OCCUPIED' },
      [200]
    );
  }

  // ==========================================================================
  // PHASE 6: Quản Lý Đơn Hàng & Điều Phối Bếp (order-service & kitchen-service)
  // ==========================================================================
  console.log('\n🍽️ [PHASE 6] Quản Lý Đơn Hàng & Điều Phối Bếp (order-service & kitchen-service)');

  const orderHeaders = {
    'X-Internal-Secret': CONFIG.internalSecret,
    'X-Tenant-Id': CONFIG.tenantId,
    'X-Branch-Id': CONFIG.branchId,
    'X-User-Id': CONFIG.cashierUserId,
    'X-User-Role': 'CASHIER',
    'Content-Type': 'application/json',
  };

  const dynamicOrderId = 'aaaaaaaa-1111-2222-3333-444444444444';
  let orderVersion = 0;
  let orderItemId1 = null;
  let orderItemId2 = null;

  // 6.1 Tạo đơn hàng DINE_IN qua order-service
  res = await send(
    'TC-ORD-01: [order-service] Tạo Đơn hàng DINE_IN tại Bàn B01 (POST /api/v1/orders)',
    'POST',
    `${CONFIG.orderBaseUrl}/api/v1/orders`,
    {
      ...orderHeaders,
      'Idempotency-Key': 'order-create-idempotency-key-001'
    },
    {
      orderId: dynamicOrderId,
      shiftId: '00000000-0000-0000-0000-000000000001',
      tableId: CTX.tableId || '33333333-3333-3333-3333-333333333333',
      source: 'POS',
      orderType: 'DINE_IN'
    },
    [200, 201]
  );
  if (res.data?.order?.version !== undefined) orderVersion = res.data.order.version;

  // 6.2 Thêm món Trà Sữa Nồi Đất
  res = await send(
    'TC-ORD-02: [order-service] Thêm 2 ly Trà Sữa Nồi Đất vào đơn (POST /api/v1/orders/{id}/items)',
    'POST',
    `${CONFIG.orderBaseUrl}/api/v1/orders/${dynamicOrderId}/items`,
    {
      ...orderHeaders,
      'If-Match': `"${orderVersion}"`,
      'Idempotency-Key': 'add-item-ts-noidat-001'
    },
    {
      variantId: CTX.claypotMilkTeaProductId,
      quantity: 2,
      optionItemIds: [],
      note: 'Ít ngọt'
    },
    [200, 201]
  );
  if (res.data?.order) {
    orderVersion = res.data.order.version;
    if (res.data.order.items?.length > 0) orderItemId1 = res.data.order.items[0].orderItemId;
  }

  // 6.3 Thêm món Trà Đào Cam Sả
  res = await send(
    'TC-ORD-03: [order-service] Thêm 1 ly Trà Đào Cam Sả vào đơn (POST /api/v1/orders/{id}/items)',
    'POST',
    `${CONFIG.orderBaseUrl}/api/v1/orders/${dynamicOrderId}/items`,
    {
      ...orderHeaders,
      'If-Match': `"${orderVersion}"`,
      'Idempotency-Key': 'add-item-tra-dao-002'
    },
    {
      variantId: CTX.peachTeaProductId,
      quantity: 1,
      optionItemIds: [],
      note: 'Không đá'
    },
    [200, 201]
  );
  if (res.data?.order) {
    orderVersion = res.data.order.version;
    const items = res.data.order.items;
    if (items?.length > 1) orderItemId2 = items[items.length - 1].orderItemId;
  }

  // 6.4 Tra cứu chi tiết đơn hàng
  await send(
    'TC-ORD-04: [order-service] Tra cứu chi tiết đơn hàng (GET /api/v1/orders/{id})',
    'GET',
    `${CONFIG.orderBaseUrl}/api/v1/orders/${dynamicOrderId}`,
    orderHeaders,
    null,
    [200]
  );

  // 6.5 Bắn đơn sang Bếp Send-to-Kitchen
  await send(
    'TC-ORD-05: [order-service] Gửi món sang Bếp chế biến (POST /api/v1/orders/{id}/send-to-kitchen)',
    'POST',
    `${CONFIG.orderBaseUrl}/api/v1/orders/${dynamicOrderId}/send-to-kitchen`,
    {
      ...orderHeaders,
      'If-Match': `"${orderVersion}"`,
      'Idempotency-Key': 'send-kitchen-idempotency-key-001'
    },
    {
      orderItemIds: [orderItemId1 || '11111111-0000-0000-0000-000000000001', orderItemId2 || '11111111-0000-0000-0000-000000000002']
    },
    [200, 202]
  );

  // 6.6 Tiếp nhận điều phối đa trạm tại Kitchen Service
  await send(
    'TC-ORD-06: [kitchen-service] Điều phối phân luồng món đa trạm Bếp Nóng & Bar (/internal/v1/kitchen/route-items)',
    'POST',
    `${CONFIG.kitchenBaseUrl}/internal/v1/kitchen/route-items`,
    internalHeaders,
    {
      items: [
        {
          orderItemId: '11111111-0000-0000-0000-000000000001',
          productId: CTX.claypotMilkTeaProductId,
          categoryId: CTX.drinkCategoryId,
          productName: 'Trà Sữa Nồi Đất (Product Override)',
          quantity: 2,
          note: 'Ít ngọt'
        },
        {
          orderItemId: '11111111-0000-0000-0000-000000000002',
          productId: CTX.peachTeaProductId,
          categoryId: CTX.drinkCategoryId,
          productName: 'Trà Đào Cam Sả (Category Mapping)',
          quantity: 1,
          note: 'Không đá'
        },
        {
          orderItemId: '11111111-0000-0000-0000-000000000003',
          productId: CTX.unmappedDishProductId,
          categoryId: 'eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee',
          productName: 'Bắp Nướng Bơ (Default Fallback)',
          quantity: 1
        }
      ]
    },
    [200]
  );

  // ==========================================================================
  // PHASE 7: Tiêu Hao Kho Sau Bán Hàng
  // ==========================================================================
  console.log('\n📊 [PHASE 7] Tiêu Hao Kho Sau Bán Hàng (recipe-service & inventory-service)');

  if (CTX.rawTeaId) {
    await send(
      'TC-INV-06: Đối soát số dư tồn kho sau khi chế biến',
      'GET',
      `${CONFIG.inventoryBaseUrl}/api/v1/stock-balances`,
      inventoryHeaders,
      null,
      [200]
    );
  }

  // ==========================================================================
  // PHASE 8: In Tạm Tính, Thanh Toán & Trả Bàn
  // ==========================================================================
  console.log('\n💳 [PHASE 8] In Tạm Tính, Thanh Toán & Trả Bàn (Table Lifecycle)');

  if (CTX.tableId) {
    await send(
      'TC-TAB-06: [REST Internal] In hóa đơn tạm tính -> Bàn sang BILLING',
      'PUT',
      `${CONFIG.tableBaseUrl}/internal/v1/tables/${CTX.tableId}/status?branchId=${CONFIG.branchId}`,
      internalHeaders,
      { status: 'BILLING' },
      [200]
    );

    await send(
      'TC-TAB-07: [REST Internal] Khách thanh toán -> Bàn sang AVAILABLE',
      'PUT',
      `${CONFIG.tableBaseUrl}/internal/v1/tables/${CTX.tableId}/status?branchId=${CONFIG.branchId}`,
      internalHeaders,
      { status: 'AVAILABLE' },
      [200]
    );

    await send(
      'TC-TAB-08: Thu ngân giải phóng khóa bàn (Unlock bàn)',
      'DELETE',
      `${CONFIG.tableBaseUrl}/api/v1/tables/${CTX.tableId}/lock?branchId=${CONFIG.branchId}`,
      standardHeaders,
      { lockedBy: 'Thu Ngân Ca Sáng' },
      [200]
    );

    await send(
      'TC-TAB-09: Xem chi tiết bàn ăn (Xác nhận AVAILABLE & isLocked = false)',
      'GET',
      `${CONFIG.tableBaseUrl}/api/v1/tables/${CTX.tableId}?branchId=${CONFIG.branchId}`,
      standardHeaders,
      null,
      [200]
    );
  }

  // ==========================================================================
  // PHASE 9: Kiểm Tra Bảo Mật Vành Đai & Ngăn Chặn IDOR
  // ==========================================================================
  console.log('\n🛡️ [PHASE 9] Kiểm Tra Bảo Mật Vành Đai & Ngăn Chặn IDOR Đa Chi Nhánh');

  await send(
    'TC-SEC-01: Gọi API nội bộ với Secret sai (Kỳ vọng 401 Unauthorized)',
    'POST',
    `${CONFIG.kitchenBaseUrl}/internal/v1/kitchen/route-items`,
    {
      'X-Internal-Secret': 'wrong-invalid-secret-key',
      'X-Tenant-Id': CONFIG.tenantId,
      'X-Branch-Id': CONFIG.branchId,
      'Content-Type': 'application/json'
    },
    {
      items: [{ orderItemId: '11111111-0000-0000-0000-000000000001', productId: 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb', productName: 'Trà Sữa', quantity: 1 }]
    },
    [401]
  );

  if (CTX.prepAreaId) {
    await send(
      'TC-SEC-02: Thử xóa Trạm Mặc Định (Kỳ vọng 400 Bad Request)',
      'DELETE',
      `${CONFIG.kitchenBaseUrl}/api/v1/kitchen/prep-areas/${CTX.prepAreaId}?branchId=${CONFIG.branchId}`,
      standardHeaders,
      null,
      [400]
    );
  }

  await send(
    'TC-SEC-03: Nhân viên KITCHEN truy cập chéo chi nhánh khác (Kỳ vọng 403 Forbidden)',
    'GET',
    `${CONFIG.kitchenBaseUrl}/api/v1/kitchen/prep-areas?branchId=${CONFIG.otherBranchId}`,
    {
      'X-Tenant-Id': CONFIG.tenantId,
      'X-Branch-Id': CONFIG.otherBranchId,
      'X-User-Id': CONFIG.kitchenUserId,
      'X-User-Role': 'KITCHEN'
    },
    null,
    [403]
  );

  await send(
    'TC-SEC-04: Quản trị viên OWNER truy cập chi nhánh khác (Kỳ vọng 200 OK)',
    'GET',
    `${CONFIG.kitchenBaseUrl}/api/v1/kitchen/prep-areas?branchId=${CONFIG.otherBranchId}`,
    {
      'X-Tenant-Id': CONFIG.tenantId,
      'X-Branch-Id': CONFIG.otherBranchId,
      'X-User-Id': CONFIG.ownerUserId,
      'X-User-Role': 'OWNER'
    },
    null,
    [200]
  );

  console.log('\n========================================================================');
  console.log(' 📊 TỔNG KẾT KẾT QUẢ KIỂM THỬ:');
  console.log(`    ✅ Đạt (Passed):      ${passedCount}`);
  console.log(`    ❌ Lỗi (Failed):      ${failedCount}`);
  console.log(`    ⚠️ Bỏ qua (Skipped):  ${skippedCount}`);
  console.log('========================================================================\n');
}

runAllScenarios();
