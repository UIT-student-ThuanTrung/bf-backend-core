-- Seed default roles for F&B multi-tenant system: MANAGER and WAITER
INSERT INTO roles (role_code, role_name, description) VALUES
('MANAGER', 'Quản lý cửa hàng', 'Quản lý nhân viên, xem báo cáo doanh thu, cấu hình thực đơn'),
('WAITER', 'Nhân viên phục vụ', 'Xem sơ đồ bàn, mở bàn, gọi món và chuyển bàn')
ON CONFLICT (role_code) DO NOTHING;
