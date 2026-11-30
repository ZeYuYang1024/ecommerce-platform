-- Persist the metadata already collected by the warehouse management UI.
ALTER TABLE warehouse_zone
    ADD COLUMN capacity INT NULL COMMENT '库区容量';

ALTER TABLE warehouse_bin
    ADD COLUMN bin_name VARCHAR(64) NULL COMMENT '库位名称',
    ADD COLUMN capacity INT NULL COMMENT '库位容量';
