# Security

Couchlight Setup changes settings on your TV over adb, so security problems matter.

## Reporting a problem

Please report security problems **privately**, not in a public issue:
on this repository's GitHub page, open the **Security** tab and choose **Report a vulnerability**.
Describe what you found and how to reproduce it. You will get an answer there.

## What the tools can reach

- **Couchlight Setup (Windows)** talks only to your TV (adb, and Kodi's web server on the TV) and,
  when you choose to download them, to the official sources of Google's adb tools, Aurora Store,
  Kodi and Shizuku. Every download is checked against a fixed SHA-256 (and, for apps, the
  developer's signing certificate) before it is used. It sends nothing else anywhere and keeps no
  copy of your data; the record that makes Undo possible stays on your TV.
- **Couchlight (on the TV)** talks to Kodi on the same TV and, only if you use "Change artwork"
  with your own key, to The Movie Database. It has no analytics and no ads.

## Network debugging

The setup needs the TV's *Network debugging* while it runs. Allow your computer once (leave
"Always allow" unticked) and switch Network debugging off again afterwards. Only the optional
*Hands-free app updates* needs it left on; see the README for what that means.
