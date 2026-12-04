-- ==========================================
-- Background tasks for patient file imports, including status and validation results
CREATE TABLE patient_import_jobs (
    id              UUID            PRIMARY KEY,
    requested_by    BIGINT          NOT NULL REFERENCES employees (id),
    created_at      TIMESTAMPTZ     NOT NULL DEFAULT now(),
    file_name       TEXT            NOT NULL,
    file_sha256     CHAR(64)        NOT NULL CHECK (file_sha256 ~ '^[0-9a-f]{64}$'),
    file_format     TEXT            NOT NULL CHECK (file_format IN ('CSV', 'XLS', 'XLSX')),
    csv_encoding    TEXT            NOT NULL CHECK (csv_encoding IN ('UTF8', 'WINDOWS_1251')),
    idempotency_key VARCHAR(100),
    status          TEXT            NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    available_at    TIMESTAMPTZ     NOT NULL DEFAULT now(),
    lease_until     TIMESTAMPTZ,
    claim_token     UUID,
    attempts        INTEGER         NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    finished_at     TIMESTAMPTZ,
    import_id       BIGINT          UNIQUE REFERENCES patient_imports (id),
    report          JSONB,
    -- A client can retry the same request using its idempotency key
    UNIQUE (requested_by, idempotency_key),
    -- The claim token identifies the worker attempt and the lease allows recovery after a failure
    CHECK ((status = 'RUNNING') = (lease_until IS NOT NULL AND claim_token IS NOT NULL)),
    CHECK ((lease_until IS NULL) = (claim_token IS NULL)),
    -- Completed tasks have a report and successful tasks link to a saved import
    CHECK ((status IN ('SUCCEEDED', 'FAILED')) = (finished_at IS NOT NULL AND report IS NOT NULL)),
    CHECK ((finished_at IS NULL) = (report IS NULL)),
    CHECK ((status = 'SUCCEEDED') = (import_id IS NOT NULL))
);

-- Find queued tasks by the time they become eligible for processing
CREATE INDEX patient_import_jobs_ready_idx
    ON patient_import_jobs (available_at, created_at) WHERE status = 'QUEUED';

-- Find running tasks with expired leases for recovery
CREATE INDEX patient_import_jobs_leased_idx
    ON patient_import_jobs (lease_until) WHERE status = 'RUNNING';
