-- 2026-12-11 — Code PIN des documents de « Mon profil » (shell /home/mon-profil).
-- One PIN per employee profile, chosen by the employee the first time they open
-- « Visualiser le contrat ». Stored as a BCrypt hash only, never in clear.
-- 5 wrong tries lock it for 15 minutes (failed_attempts / locked_until).
-- Rollback: DROP TABLE dbo.employee_document_pins;
IF OBJECT_ID('dbo.employee_document_pins', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.employee_document_pins (
        profile_id      BIGINT        NOT NULL CONSTRAINT PK_employee_document_pins PRIMARY KEY,
        pin_hash        NVARCHAR(100) NOT NULL,
        failed_attempts INT           NOT NULL CONSTRAINT DF_edp_failed DEFAULT 0,
        locked_until    DATETIME2     NULL,
        created_at      DATETIME2     NOT NULL CONSTRAINT DF_edp_created DEFAULT SYSUTCDATETIME(),
        updated_at      DATETIME2     NOT NULL CONSTRAINT DF_edp_updated DEFAULT SYSUTCDATETIME(),
        CONSTRAINT FK_edp_profile FOREIGN KEY (profile_id) REFERENCES dbo.employee_profiles(id)
    );
END
GO
