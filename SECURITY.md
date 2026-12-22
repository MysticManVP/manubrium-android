# Security

Found a way to get at someone's server, sign-in or files through this app? Please report it privately:
**Security > Report a vulnerability** on this repository's GitHub page. Please don't open a public issue for it.

How the app protects you:

- Sign-in tokens are encrypted with a key in the Android Keystore, and left out of backups.
- The token is sent only to your own server. Passwords never follow a redirect.
- A typed address means https. The app warns before a password would travel unencrypted over the internet.
- Plain http and your own certificates are allowed, because many home servers need them.
- Other apps can't see or control what plays, and web pages can't open or start anything.
- Releases log nothing about your server or titles. There is no tracking. The only outside service contacted is GitHub, to look for updates, which you can turn off.
