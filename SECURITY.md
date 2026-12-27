# Security

Please report vulnerabilities through [GitHub's private form](https://github.com/colamong/naite/security/advisories/new),
not in a public issue. The latest 0.x version gets fixes.

From 0.4.0 on, GitHub attests which commit and workflow built the two jars. The same jars are on Maven Central, so you can
check the one that your build downloaded:

```bash
gh attestation verify naite-0.4.0.jar --repo colamong/naite \
  --signer-workflow colamong/naite/.github/workflows/release.yml --source-ref refs/tags/v0.4.0
```

Good to know when you use naite:

- naite does not check who may read or write a bundle. Your application does.
- Documents are compressed, not encrypted. Bundle names, document keys, authors and messages are plain text, so keep
  personal data out of bundle names.
- If you add your own `CHECK` constraints to the tables of naite, set `logServerErrorDetail=false` in the JDBC URL.
  Otherwise PostgreSQL quotes the refused row, and with it compressed text, in the exception that naite passes on.
- Removed versions stay on disk until PostgreSQL vacuums the rows, and in backups until those expire.
