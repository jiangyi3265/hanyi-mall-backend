-- Apply before replacing the backend. Existing authorizations and accepted bids are preserved.
-- One durable response per lot, refreshed by each valid bid or proxy configuration change.
CREATE TABLE IF NOT EXISTS live_proxy_response (
 auction_id BIGINT NOT NULL PRIMARY KEY,
 due_at DATETIME(3) NOT NULL,
 KEY live_proxy_response_due(due_at,auction_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
