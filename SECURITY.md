# Security policy

## Supported versions

Only the latest release receives fixes. Please check that the problem still happens there before reporting.

## Reporting a vulnerability

Report it privately through GitHub: open the repository's **Security** tab and choose **Report a vulnerability**.
Only the maintainers can see the report. Please do not open a public issue or pull request for security problems.

Include what is affected (for example NAS credentials or files on the phone), the steps to reproduce, and the app version.
You can expect a first reply within two weeks.

## Known limitations

The NAS password is stored in plain text in the app's private storage. Other apps cannot read it, but anyone with root access to the phone can.
This is documented in the README's known limitations and is not treated as a vulnerability.
