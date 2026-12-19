param([string]$TenantName = 'AnLaGhien')

$ErrorActionPreference = 'Stop'
$container = 'bf-team-local-postgres-1'
$project = docker inspect --format '{{index .Config.Labels "com.docker.compose.project"}}' $container
if ($LASTEXITCODE -ne 0 -or $project -ne 'bf-team-local') {
    throw 'The BF local PostgreSQL container is required.'
}

function Invoke-LocalSql([string]$Database, [string]$Sql, [string[]]$Variables = @()) {
    $result = $Sql | docker exec -i $container sh -c 'exec psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" "$@"' -- -d $Database @Variables
    if ($LASTEXITCODE -ne 0) { throw "Dashboard seed failed in $Database." }
    return $result
}

$scopeQuery = @'
SELECT t.id, b.id, t.owner_id, (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date
FROM tenants t JOIN branches b ON b.tenant_id = t.id
JOIN users u ON u.id = t.owner_id AND u.tenant_id = t.id
WHERE lower(t.tenant_name) = lower(:'tenant_name')
  AND b.is_default AND b.status = 'ACTIVE' AND u.status = 'ACTIVE';
'@
$scope = @(Invoke-LocalSql 'auth_db' $scopeQuery @('-v', "tenant_name=$TenantName"))
if ($scope.Count -ne 1) { throw 'Expected one matching tenant with an active owner and default branch.' }
$tenantId, $branchId, $ownerId, $businessDate = $scope[0].Split('|')
$variables = @('-v', "tenant=$tenantId", '-v', "branch=$branchId", '-v', "owner=$ownerId", '-v', "day=$businessDate")

$shiftQuery = @'
SELECT shift_id FROM cash_shifts
WHERE tenant_id = :'tenant'::uuid AND branch_id = :'branch'::uuid
ORDER BY opened_at DESC, shift_id LIMIT 1;
'@
$shiftId = Invoke-LocalSql 'cashflow_db' $shiftQuery $variables
if (!$shiftId) { throw 'An existing local shift is required to associate the sample orders.' }
$variables += @('-v', "shift=$shiftId")

$orderSeed = @'
BEGIN;
CREATE TEMP TABLE dashboard_seed_orders ON COMMIT DROP AS
SELECT n, amount,
       md5('bf-dashboard:' || :'branch' || ':table:' || (1 + (n - 1) % 2))::uuid AS table_id,
       md5('bf-dashboard:' || :'branch' || ':payment:' || :'day' || ':' || n)::uuid AS payment_id,
       md5('bf-dashboard:' || :'branch' || ':paid:' || :'day' || ':' || n)::uuid AS order_id
FROM (VALUES (1,85000), (2,120000), (3,156000), (4,72000), (5,215000),
             (6,98000), (7,140000), (8,114000)) AS orders(n, amount);

INSERT INTO orders (order_id, tenant_id, branch_id, shift_id, table_id, source, status, holds_table,
                    claim_epoch, version, created_by, created_at, completed_at)
SELECT order_id, :'tenant'::uuid, :'branch'::uuid, :'shift'::uuid, table_id, 'POS', 'PAID', false,
       1, 1, :'owner'::uuid, (:'day'::date + time '00:00') AT TIME ZONE 'Asia/Ho_Chi_Minh',
       (:'day'::date + time '00:00') AT TIME ZONE 'Asia/Ho_Chi_Minh'
FROM dashboard_seed_orders
ON CONFLICT (order_id) DO NOTHING;

INSERT INTO order_payments (payment_id, tenant_id, branch_id, order_id, payment_method, amount,
                            status, transaction_reference, paid_by, paid_at)
SELECT payment_id, :'tenant'::uuid, :'branch'::uuid, order_id, 'CASH', amount, 'COMPLETED',
       'DEMO-DASHBOARD-' || :'day' || '-' || n, :'owner'::uuid,
       (:'day'::date + time '00:00') AT TIME ZONE 'Asia/Ho_Chi_Minh'
FROM dashboard_seed_orders
ON CONFLICT (payment_id) DO NOTHING;

INSERT INTO orders (order_id, tenant_id, branch_id, shift_id, table_id, source, status, holds_table,
                    claim_epoch, version, created_by, created_at)
SELECT md5('bf-dashboard:' || :'branch' || ':open:' || n)::uuid,
       :'tenant'::uuid, :'branch'::uuid, :'shift'::uuid,
       md5('bf-dashboard:' || :'branch' || ':table:' || n)::uuid, 'POS', 'PENDING', true,
       1, 1, :'owner'::uuid, now()
FROM generate_series(1, 2) AS n
ON CONFLICT (order_id) DO NOTHING;

SELECT count(*) AS seeded_payments, sum(p.amount) AS seeded_revenue
FROM order_payments p JOIN dashboard_seed_orders s USING (payment_id)
WHERE p.tenant_id = :'tenant'::uuid AND p.branch_id = :'branch'::uuid AND p.status = 'COMPLETED';
COMMIT;
'@
$orderSummary = Invoke-LocalSql 'order_db' $orderSeed $variables

$tableSeed = @'
BEGIN;
INSERT INTO areas (id, tenant_id, branch_id, area_code, area_name, sort_order, is_active, created_at, updated_at)
VALUES (md5('bf-dashboard:' || :'branch' || ':area')::uuid, :'tenant'::uuid, :'branch'::uuid,
        'DEMO-DASHBOARD', 'Demo Dashboard', 99, true, now(), now())
ON CONFLICT (id) DO NOTHING;

INSERT INTO tables (id, tenant_id, branch_id, area_id, table_code, table_name, capacity, pos_x, pos_y,
                    status, current_order_id, current_amount, occupied_at, version, is_active,
                    created_at, updated_at, claim_epoch, order_version, shape, rotation)
SELECT md5('bf-dashboard:' || :'branch' || ':table:' || n)::uuid,
       :'tenant'::uuid, :'branch'::uuid, md5('bf-dashboard:' || :'branch' || ':area')::uuid,
       'DEMO-BAN-' || n, 'Demo - Ban ' || n, 4, (n - 1) * 140, 0,
       CASE n WHEN 1 THEN 'OCCUPIED' ELSE 'BILLING' END,
       md5('bf-dashboard:' || :'branch' || ':open:' || n)::uuid, 0, now(), 1, true,
       now(), now(), 1, 1, 'SQUARE', 0
FROM generate_series(1, 2) AS n
ON CONFLICT (id) DO NOTHING;

SELECT count(*) FROM tables
WHERE tenant_id = :'tenant'::uuid AND branch_id = :'branch'::uuid
  AND area_id = md5('bf-dashboard:' || :'branch' || ':area')::uuid AND is_active
  AND status IN ('OCCUPIED', 'BILLING');
COMMIT;
'@
$openTables = Invoke-LocalSql 'table_db' $tableSeed $variables

$payments, $revenue = $orderSummary.Split('|')
[pscustomobject]@{
    Database = $container
    Tenant = $TenantName
    BusinessDate = $businessDate
    SeededPaidOrders = $payments
    SeededRevenueVnd = $revenue
    SeededOpenTables = $openTables
}
