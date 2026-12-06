ALTER TABLE tenant_profiles
  DROP FOREIGN KEY fk_tp_anchor_place,
  DROP COLUMN anchor_place_id;

DROP TABLE IF EXISTS nearby_places;
