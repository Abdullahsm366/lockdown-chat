---
version: "0.1.2"
level: auto
processes:
  design: auto
  implementation: auto
  testing: auto
  documentation: auto
  review: auto
  deployment: auto
---

# AI declaration

Lockdown Chat was built with AI. This file says where AI was used and how much, in the format of [ai-declaration.md](https://ai-declaration.md/).

| Part of the project | AI involvement |
|---|---|
| Design: architecture, system design | Generated |
| Implementation: production code | Generated |
| Testing: tests, test plans, QA | Generated |
| Documentation: docs, comments, README, release notes | Generated |
| Review: code review | Generated |
| Deployment: CI/CD configuration | Generated |

"Generated" means that a human prompted and AI produced the result. It is the level `auto` in the block at the top.

## Notes

- Abdullah sm set the requirements, made the product decisions and tried the programs on their own devices. What was tried is listed under "Status" in the [README](README.md).
- No person has reviewed the code line by line.
- The security review inside the project was also done with AI. No independent expert has reviewed the code or the encryption.
- To report a security problem, see [SECURITY.md](SECURITY.md).
