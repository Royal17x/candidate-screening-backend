UPDATE analyses
SET expires_at = created_at + INTERVAL '7 days'
WHERE expires_at IS NULL
  AND status IN ('COMPLETED', 'PARTIAL', 'FAILED', 'CANCELLED');
