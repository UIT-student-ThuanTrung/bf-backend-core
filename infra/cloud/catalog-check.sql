CREATE ROLE bf_p31_test NOLOGIN NOINHERIT NOSUPERUSER NOBYPASSRLS;
GRANT bf_p31_test TO bf_qa_migrator;
GRANT USAGE ON SCHEMA public TO bf_p31_test;
GRANT SELECT,INSERT ON categories,products,product_branch_settings TO bf_p31_test;
GRANT EXECUTE ON FUNCTION catalog_quote_setting(uuid,uuid,uuid) TO bf_p31_test;
SET LOCAL ROLE bf_p31_test;
DO $test$
DECLARE a uuid:=gen_random_uuid(); b uuid:=gen_random_uuid(); br uuid:=gen_random_uuid(); cat uuid:=gen_random_uuid(); p uuid:=gen_random_uuid();
BEGIN
 IF NOT row_security_active('product_branch_settings') OR NOT row_security_active('products') THEN RAISE EXCEPTION 'rls'; END IF;
 PERFORM set_config('app.tenant_id',a::text,true);
 INSERT INTO categories(id,tenant_id,category_code,category_name) VALUES(cat,a,'QA','QA');
 INSERT INTO products(id,tenant_id,category_id,product_code,product_name,price,unit) VALUES(p,a,cat,'QA','QA',1,'item');
 INSERT INTO product_branch_settings(tenant_id,branch_id,product_id) VALUES(a,br,p);
 PERFORM set_config('app.tenant_id',b::text,true);
 IF EXISTS(SELECT FROM product_branch_settings WHERE product_id=p) THEN RAISE EXCEPTION 'rls leak'; END IF;
 IF (SELECT count(*) FROM catalog_quote_setting(a,br,p))<>1 OR current_setting('app.tenant_id') IS DISTINCT FROM b::text THEN RAISE EXCEPTION 'successful restore'; END IF;
 IF EXISTS(SELECT FROM catalog_quote_setting(a,gen_random_uuid(),p)) OR EXISTS(SELECT FROM catalog_quote_setting(b,br,p)) THEN RAISE EXCEPTION 'wrong branch/tenant'; END IF;
 IF current_setting('app.tenant_id') IS DISTINCT FROM b::text THEN RAISE EXCEPTION 'empty restore'; END IF;
END $test$;
RESET ROLE;
REVOKE SELECT ON product_branch_settings FROM bf_p31_test;
SET LOCAL ROLE bf_p31_test;
DO $test$
DECLARE b uuid:=current_setting('app.tenant_id')::uuid;
BEGIN
 BEGIN
   PERFORM * FROM catalog_quote_setting(gen_random_uuid(),gen_random_uuid(),gen_random_uuid());
   RAISE EXCEPTION 'unexpected read';
 EXCEPTION WHEN insufficient_privilege THEN NULL; END;
 IF current_setting('app.tenant_id') IS DISTINCT FROM b::text THEN RAISE EXCEPTION 'error restore'; END IF;
END $test$;
