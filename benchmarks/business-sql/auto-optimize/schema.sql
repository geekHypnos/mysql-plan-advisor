CREATE TABLE orders (
  id INT NOT NULL PRIMARY KEY,
  created_at DATETIME(6),
  state INT,
  label VARCHAR(16),
  KEY ix_created_at (created_at),
  KEY ix_state (state)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
