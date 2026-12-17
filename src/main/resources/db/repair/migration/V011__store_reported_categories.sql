-- Keep the legacy category foreign key and record immutable per-ticket text.
ALTER TABLE repair_tickets ADD COLUMN reported_category VARCHAR(128) NULL AFTER category_id;
UPDATE repair_tickets t JOIN repair_categories c ON c.id=t.category_id
SET t.reported_category=c.name WHERE t.reported_category IS NULL;
INSERT INTO repair_categories(code,name,status)
SELECT 'STORE_REPORTED_INTERNAL','门店填报','ACTIVE'
WHERE NOT EXISTS(SELECT 1 FROM repair_categories WHERE code='STORE_REPORTED_INTERNAL');
