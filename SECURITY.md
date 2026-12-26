# Security

Please report vulnerabilities through [GitHub's private form](https://github.com/colamong/naite/security/advisories/new),
not in a public issue. The latest 0.x version gets fixes.

Good to know when you use naite:

- naite does not check who may read or write a bundle. Your application does.
- Documents are compressed, not encrypted. Bundle names, document keys, authors and messages are plain text, so keep
  personal data out of bundle names.
- If you add your own `CHECK` constraints to the tables of naite, set `logServerErrorDetail=false` in the JDBC URL.
  Otherwise PostgreSQL quotes the refused row, and with it compressed text, in the exception that naite passes on.
- Removed versions stay on disk until PostgreSQL vacuums the rows, and in backups until those expire.
