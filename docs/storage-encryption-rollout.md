# AmenMoa production storage encryption

The dev GitOps overlay runs MySQL 8.4 with the `amenmoa-mysql-data` PVC in `amenmoa-dev`. Its manifest does not declare a MySQL keyring or an encrypted StorageClass. Inspect the live PVC and host storage before concluding whether the volume is already encrypted.

| Data | Storage to verify |
| --- | --- |
| Account names, email, pending contact-email changes | MySQL application database |
| Passwords | Spring BCrypt hashes and credentials managed by Supabase Auth |
| Prayer titles, prayer text, comments and records | MySQL application database and user-device drafts when present |
| Profile images | Application photo storage and backups. Confirm the configured backend before migration. |
| Historical exports and snapshots | Each backup destination and its retention configuration |

Keep passwords as one-way hashes. The storage migration does not need plaintext passwords or access to Supabase's authentication database. Confirm storage and backup encryption for the managed Supabase project separately.

## Read-only MySQL inventory

Run with a database account authorized to read these metadata views. These queries return configuration and table names.

```sql
SHOW GLOBAL VARIABLES
WHERE Variable_name IN (
  'default_table_encryption', 'innodb_redo_log_encrypt',
  'innodb_undo_log_encrypt', 'binlog_encryption'
);

SELECT NAME, ENCRYPTION
FROM information_schema.INNODB_TABLESPACES
WHERE NAME LIKE 'amenmoa/%'
ORDER BY NAME;

SELECT component_urn FROM mysql.component WHERE component_urn LIKE '%keyring%';
```

## Migration gates

1. Provision encrypted durable storage, or configure a supported MySQL 8.4 keyring with protected, durable key storage. Keep recovery credentials separate from backups. Verify the target keyring and redo, undo and binary-log settings using an isolated instance. If using volume encryption, include any separately mounted MySQL logs.
2. Create an encrypted backup and complete an isolated restore. A logical SQL export contains readable values before separate backup encryption, even when its source tablespace is encrypted.
3. Test a migration of the restored copy, including existing rows and new tables. For MySQL tablespace encryption, verify the schema default and every existing tablespace. For encrypted volumes, migrate to a separate encrypted PVC and verify the underlying storage. Use a maintenance window and retain the proven rollback copy under restricted access.
4. Verify login, email verification, prayer feed, comments, timers, notification delivery, profile images and backup restore before cutover. Retire old plaintext copies under the existing retention policy once the new restore path is proven. Browser drafts and managed services require their own storage controls.

Storage encryption protects stored files and backups. An authorized running application can still read the data needed for search, notifications and account recovery. Use application-level encryption with versioned keys and keyed indexes if the requirement includes hiding selected values from database operators.
