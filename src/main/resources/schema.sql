CREATE TABLE IF NOT EXISTS users (
  id uuid PRIMARY KEY,
  role text NOT NULL CHECK (role IN ('customer','restaurant','rider','admin')),
  name text NOT NULL,
  email text UNIQUE,
  password_hash text,
  lat double precision,
  lng double precision
);
CREATE TABLE IF NOT EXISTS riders (
  id uuid PRIMARY KEY REFERENCES users(id),
  capacity int NOT NULL CHECK (capacity BETWEEN 1 AND 10),
  load int NOT NULL DEFAULT 0,
  -- last line of defence: the database itself refuses over-assignment
  CONSTRAINT rider_load_within_capacity CHECK (load >= 0 AND load <= capacity)
);
CREATE TABLE IF NOT EXISTS orders (
  id uuid PRIMARY KEY,
  customer_id uuid NOT NULL REFERENCES users(id),
  restaurant_id uuid NOT NULL REFERENCES users(id),
  rider_id uuid REFERENCES riders(id),
  status text NOT NULL CHECK (status IN ('PLACED','ACCEPTED','READY','PICKED_UP','DELIVERED','CANCELLED')),
  items jsonb NOT NULL,
  total numeric(12,2) NOT NULL,
  paid boolean NOT NULL DEFAULT false,
  r_lat double precision NOT NULL, r_lng double precision NOT NULL,
  d_lat double precision NOT NULL, d_lng double precision NOT NULL,
  created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  assigned_at timestamptz
);
CREATE INDEX IF NOT EXISTS orders_waiting ON orders(created_at) WHERE status='READY' AND rider_id IS NULL;
CREATE INDEX IF NOT EXISTS orders_rider_active ON orders(rider_id) WHERE status IN ('READY','PICKED_UP');
CREATE INDEX IF NOT EXISTS orders_customer ON orders(customer_id, created_at DESC);
CREATE TABLE IF NOT EXISTS order_events (
  seq bigserial PRIMARY KEY,
  order_id uuid NOT NULL REFERENCES orders(id),
  event text NOT NULL,
  at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX IF NOT EXISTS order_events_order ON order_events(order_id, seq);
CREATE TABLE IF NOT EXISTS offers (
  id uuid PRIMARY KEY,
  order_id uuid NOT NULL REFERENCES orders(id),
  rider_id uuid NOT NULL REFERENCES riders(id),
  status text NOT NULL CHECK (status IN ('PENDING','ACCEPTED','EXPIRED','CANCELLED')),
  created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  expires_at timestamptz NOT NULL
);
-- at most one live offer and at most one accepted offer per order
CREATE UNIQUE INDEX IF NOT EXISTS offers_one_pending ON offers(order_id) WHERE status='PENDING';
CREATE UNIQUE INDEX IF NOT EXISTS offers_one_accepted ON offers(order_id) WHERE status='ACCEPTED';
CREATE INDEX IF NOT EXISTS offers_rider_pending ON offers(rider_id) WHERE status='PENDING';
CREATE INDEX IF NOT EXISTS offers_order ON offers(order_id);
CREATE TABLE IF NOT EXISTS idempotency_keys (
  customer_id uuid NOT NULL,
  key text NOT NULL,
  request_hash text NOT NULL,
  order_id uuid NOT NULL,
  PRIMARY KEY (customer_id, key)
);
CREATE TABLE IF NOT EXISTS payment_events (
  id text PRIMARY KEY,
  order_id uuid NOT NULL,
  amount numeric(12,2) NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE orders ADD COLUMN IF NOT EXISTS next_dispatch_at timestamptz NOT NULL DEFAULT clock_timestamp();
