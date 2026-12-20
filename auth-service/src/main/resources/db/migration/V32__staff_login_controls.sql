ALTER TABLE staff_activity DROP CONSTRAINT staff_activity_action_check;
ALTER TABLE staff_activity ADD CONSTRAINT staff_activity_action_check CHECK
    (action IN ('STAFF_CREATE','STAFF_BRANCH','STAFF_UNLOCK','STAFF_LOCK','STAFF_RESTORE','STAFF_RESET','STAFF_PIN'));
