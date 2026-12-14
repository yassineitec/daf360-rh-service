-- Code PIN des documents — changement + « code oublié » par e-mail (2026-12-11).
-- The reset code (6 digits, mailed to the employee's work address) is stored hashed, lives
-- 10 minutes and allows 5 tries. Idempotent.
IF COL_LENGTH('dbo.employee_document_pins', 'reset_code_hash') IS NULL
    ALTER TABLE dbo.employee_document_pins ADD reset_code_hash NVARCHAR(100) NULL;
IF COL_LENGTH('dbo.employee_document_pins', 'reset_expires_at') IS NULL
    ALTER TABLE dbo.employee_document_pins ADD reset_expires_at DATETIME2 NULL;
IF COL_LENGTH('dbo.employee_document_pins', 'reset_attempts') IS NULL
    ALTER TABLE dbo.employee_document_pins ADD reset_attempts INT NOT NULL
        CONSTRAINT DF_employee_document_pins_reset_attempts DEFAULT 0;
IF COL_LENGTH('dbo.employee_document_pins', 'reset_sent_at') IS NULL
    ALTER TABLE dbo.employee_document_pins ADD reset_sent_at DATETIME2 NULL;
