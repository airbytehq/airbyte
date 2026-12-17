## Version 0.1.0

[#NNNNN](https://github.com/airbytehq/airbyte/pull/NNNNN) — First release of `bulk-cdk-toolkit-security`, a toolkit for security code that sources and destinations share. It depends on `bulk-cdk-core-base` 1.1.0 only and has its own version. A connector gets it only by adding `'security:0.1.0'` to `toolkits` in its build file; no connector uses it yet. This release contains the module and its release process: `SecurityToolkit.version` tells which release is on the classpath, and the test fixture `SecurityToolkitAssertions.assertVersionAtLeast` checks it in a connector test.
