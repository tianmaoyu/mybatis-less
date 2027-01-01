-- Single-session test only. Use a fresh connection and stop on the first error.
-- Each assertion inserts 1 into the guard. A failed check violates its constraint.
CREATE TEMPORARY TABLE less_check (
    test_name varchar(64) PRIMARY KEY,
    ok integer NOT NULL CHECK (ok = 1)
);
CREATE TEMPORARY TABLE less_stock (
    id bigint PRIMARY KEY,
    warehouse_id bigint NOT NULL,
    material_code varchar(64) NOT NULL,
    available_qty integer NOT NULL CHECK (available_qty >= 0),
    UNIQUE (warehouse_id, material_code)
);
START TRANSACTION;
INSERT INTO less_stock (id, warehouse_id, material_code, available_qty)
VALUES (101, 1, 'M-01', 5), (102, 1, 'M-02', 5), (103, 2, 'M-02', 8);

-- Equal quantities need a deterministic tiebreaker. The second warehouse must stay out.
INSERT INTO less_check
SELECT 'page-2', CASE WHEN (
    SELECT id FROM less_stock
    WHERE warehouse_id = 1 AND (material_code = 'M-01' OR material_code = 'M-02')
    ORDER BY available_qty DESC, id ASC LIMIT 1 OFFSET 1
) = 102 THEN 1 ELSE 0 END;

UPDATE less_stock SET available_qty = available_qty - 3
WHERE warehouse_id = 1 AND id = 101 AND available_qty >= 3;
UPDATE less_stock SET available_qty = available_qty - 3
WHERE warehouse_id = 1 AND id = 101 AND available_qty >= 3;
INSERT INTO less_check
SELECT 'deduct-once', CASE WHEN COUNT(*) = 1 AND MIN(available_qty) = 2 THEN 1 ELSE 0 END
FROM less_stock WHERE id = 101;

SAVEPOINT before_batch;
UPDATE less_stock SET available_qty =
    CASE id WHEN 101 THEN 6 WHEN 102 THEN 7 ELSE available_qty END
WHERE id IN (101, 102);
INSERT INTO less_check
SELECT 'common-batch', CASE WHEN COUNT(*) = 3 THEN 1 ELSE 0 END FROM less_stock
WHERE (id = 101 AND available_qty = 6) OR (id = 102 AND available_qty = 7)
   OR (id = 103 AND available_qty = 8);
-- Rewind the baseline before trying the optimized form. This also removes its guard row.
ROLLBACK TO SAVEPOINT before_batch;
UPDATE "less_stock" AS s SET "available_qty" = v.qty
FROM (VALUES (101::bigint, 6::integer), (102::bigint, 7::integer)) AS v(id, qty)
WHERE s."id" = v.id;
INSERT INTO less_check
SELECT 'postgresql-batch', CASE WHEN COUNT(*) = 3 THEN 1 ELSE 0 END FROM less_stock
WHERE (id = 101 AND available_qty = 6) OR (id = 102 AND available_qty = 7)
   OR (id = 103 AND available_qty = 8);

INSERT INTO less_stock (id, warehouse_id, material_code, available_qty)
VALUES (104, 1, 'M-01', 9)
ON CONFLICT (warehouse_id, material_code) DO UPDATE SET available_qty = excluded.available_qty
RETURNING id, available_qty;
INSERT INTO less_check
SELECT 'conflict', CASE WHEN COUNT(*) = 1 THEN 1 ELSE 0 END
FROM less_stock WHERE id = 101 AND available_qty = 9;

DELETE FROM less_stock WHERE id IN (101, 102);
INSERT INTO less_check
SELECT 'delete-by-ids', CASE WHEN COUNT(*) = 1 AND MIN(id) = 103 THEN 1 ELSE 0 END
FROM less_stock;
SELECT COUNT(*) AS expected_five_checks FROM less_check;
SELECT * FROM less_check ORDER BY test_name;
ROLLBACK;
SELECT COUNT(*) AS expected_zero_after_rollback FROM less_stock;
