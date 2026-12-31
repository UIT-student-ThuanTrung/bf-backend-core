CREATE ROLE bf_p31_test NOLOGIN NOINHERIT NOSUPERUSER NOBYPASSRLS;
GRANT bf_p31_test TO bf_qa_migrator;
GRANT USAGE ON SCHEMA public TO bf_p31_test;
GRANT SELECT,INSERT,UPDATE ON tenants,users,auth_access_tenant_state,auth_access_user_state,auth_identity_state,user_roles TO bf_p31_test;
GRANT SELECT ON roles TO bf_p31_test;
GRANT DELETE ON user_roles TO bf_p31_test;
SET LOCAL ROLE bf_p31_test;
DO $test$
DECLARE a uuid:=gen_random_uuid(); b uuid:=gen_random_uuid(); u uuid:=gen_random_uuid(); v uuid:=gen_random_uuid();
BEGIN
 IF NOT row_security_active('users') OR NOT row_security_active('user_roles') OR NOT row_security_active('auth_access_tenant_state') THEN RAISE EXCEPTION 'rls'; END IF;
 INSERT INTO tenants(id,tenant_code,tenant_name) VALUES (a,a::text,'test'),(b,b::text,'test');
 IF nullif(current_setting('bf.revision_tenant',true),'') IS NOT NULL THEN RAISE EXCEPTION 'initial tenant'; END IF;
 PERFORM set_config('bf.revision_tenant',b::text,true);
 UPDATE tenants SET status='SUSPENDED' WHERE id=a;
 IF current_setting('bf.revision_tenant') IS DISTINCT FROM b::text OR EXISTS(SELECT FROM auth_access_tenant_state WHERE tenant_id=a) THEN RAISE EXCEPTION 'tenant restore'; END IF;
 PERFORM set_config('bf.revision_tenant',a::text,true);
 IF (SELECT revision FROM auth_access_tenant_state WHERE tenant_id=a) IS DISTINCT FROM 1::bigint THEN RAISE EXCEPTION 'tenant revision'; END IF;
 PERFORM set_config('app.tenant_id',a::text,true);
 INSERT INTO users(id,tenant_id,username,full_name,role_code) VALUES (u,a,u::text,'test','CASHIER');
 PERFORM set_config('bf.auth_subject',v::text,true);
 INSERT INTO user_roles(user_id,tenant_id,role_id) VALUES (u,a,(SELECT id FROM roles WHERE role_code='CASHIER'));
 DELETE FROM user_roles WHERE user_id=u;
 IF current_setting('bf.auth_subject') IS DISTINCT FROM v::text OR (SELECT revision FROM auth_access_user_state WHERE user_id=u) IS DISTINCT FROM 2::bigint THEN RAISE EXCEPTION 'membership restore/revision'; END IF;
 PERFORM set_config('app.tenant_id',b::text,true);
 IF EXISTS(SELECT FROM users WHERE id=u) THEN RAISE EXCEPTION 'user leak'; END IF;
 BEGIN
   INSERT INTO user_roles(user_id,tenant_id,role_id) VALUES (u,a,(SELECT id FROM roles WHERE role_code='CASHIER'));
   RAISE EXCEPTION 'cross tenant write';
 EXCEPTION WHEN insufficient_privilege THEN NULL; END;
END $test$;
RESET ROLE;
REVOKE INSERT ON auth_access_tenant_state,auth_identity_state FROM bf_p31_test;
SET LOCAL ROLE bf_p31_test;
DO $fail$
DECLARE
 prior_t text:=current_setting('bf.revision_tenant');
 prior_s text:=current_setting('bf.auth_subject');
 t uuid:=gen_random_uuid();
 actor uuid;
BEGIN
 BEGIN
   INSERT INTO tenants(id,tenant_code,tenant_name) VALUES(t,t::text,'failed');
   RAISE EXCEPTION 'missing tenant trigger failure';
 EXCEPTION WHEN insufficient_privilege THEN
   IF SQLERRM NOT LIKE '%auth_access_tenant_state%' THEN RAISE; END IF;
 END;
 IF current_setting('bf.revision_tenant') IS DISTINCT FROM prior_t OR EXISTS(SELECT FROM tenants WHERE id=t) THEN RAISE EXCEPTION 'tenant error rollback'; END IF;
 PERFORM set_config('app.tenant_id',prior_t,true);
 SELECT id INTO STRICT actor FROM users WHERE tenant_id=prior_t::uuid;
 BEGIN
   INSERT INTO user_roles(user_id,tenant_id,role_id) VALUES(actor,prior_t::uuid,(SELECT id FROM roles WHERE role_code='CASHIER'));
   RAISE EXCEPTION 'missing membership trigger failure';
 EXCEPTION WHEN insufficient_privilege THEN
   IF SQLERRM NOT LIKE '%auth_identity_state%' THEN RAISE; END IF;
 END;
 IF current_setting('bf.auth_subject') IS DISTINCT FROM prior_s OR EXISTS(SELECT FROM user_roles WHERE user_id=actor) THEN RAISE EXCEPTION 'membership error rollback'; END IF;
END $fail$;
