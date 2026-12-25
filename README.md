<div align="center">

<p><img src="fastlane/metadata/android/en-US/images/icon.png" width="150"></p>
<h2><b>ZeroTor</b></h2>
<h4>Fast download manager and torrent client for Android.</h4>

</div>

ZeroTor is a fork of [LibreTorrent](https://github.com/proninyaroslav/libretorrent) by Yaroslav Pronin and its
contributors. The torrent client is theirs. ZeroTor adds an HTTP downloader, a new look, and a way to
use it from Aniyomi. It isn't affiliated with LibreTorrent, Aniyomi or 1DM.

<div align="center">

[<img src="art/screenshots/zerotor_phone.png" width=200>](art/screenshots/zerotor_phone.png)
[<img src="art/screenshots/zerotor_tablet.png" width=560>](art/screenshots/zerotor_tablet.png)

</div>

The rings are live: each one shows which parts of a running download have arrived.

## Downloader

* **Up to 128 connections per file** (64 by default). It starts with 32 and adds more only while that helps.
* **No waiting for slow connections.** Each connection takes pieces sized to its speed. When one runs
  dry it takes over part of a slower one's work, and the last pieces are raced over several connections.
* **Gets around per-connection throttling.** Connections that get slowed down after a fast start are
  replaced with new ones.
* **ISP shield.** Uses encrypted DNS, and splits the first packet of a TLS connection so that simple
  filters can't read the site name in it. By default it only switches on when a direct connection fails.
  Certificates are always checked. It is not a VPN: your provider still sees which addresses you connect to,
  and it can't beat a cap on your whole line.
* **HLS (`.m3u8`)**, including AES-128, saved as one file. Not supported: DASH, live streams, DRM, and
  streams that keep the audio in a separate playlist.
* Pause and resume, also after a restart. Wi-Fi only mode is respected.

## Using it with Aniyomi

Aniyomi and its forks only offer downloaders whose application ID is on a fixed list. The `aniyomi`
build of ZeroTor therefore uses the ID of 1DM Lite (`idm.internet.download.manager.adm.lite`), so the
two can't be installed side by side. Don't publish this build in app stores.

1. Install the `aniyomi` build, open it, and allow access to all files.
2. In Aniyomi: *Settings → Downloads*, turn on *Always use external downloader for anime* and pick **ZeroTor**
   under *Downloader app preference*.
3. Download an episode. ZeroTor saves it to Aniyomi's episode folder without asking.

If ZeroTor can't tell which folder the episode belongs to, it opens a sheet with the link filled in.

## Torrents

Everything from LibreTorrent 4.1.1: BitTorrent 2.0 and WebTorrent, choosing and streaming files, RSS,
scheduling, creating torrents, IP filters, proxies, Android TV. Connection limits are higher by default.

## Building

Needs JDK 21 and the Android SDK (platform 36).

    ./gradlew testBaseDebugUnitTest      # tests
    ./gradlew assembleBaseRelease        # normal build, app.zerotor
    ./gradlew assembleAniyomiRelease     # build for Aniyomi

To sign releases, copy `key.properties.example` to `key.properties` and fill it in. Debug builds have
another application ID, so Aniyomi doesn't list them.

## Credits

* [LibreTorrent](https://github.com/proninyaroslav/libretorrent), [contributors](CONTRIBUTING.md) and
  [translators](https://hosted.weblate.org/engage/libretorrent/). To support its development, see the
  donation links there.
* [libtorrent4j](https://github.com/aldenml/libtorrent4j), [OkHttp](https://square.github.io/okhttp/)

## 🔒 Privacy Policy

Please see our [Privacy Policy](PRIVACY.md).

## 📄 License

[![Large GPLv3 logo with “Free as in Freedom”](https://www.gnu.org/graphics/gplv3-with-text-136x68.png)](http://www.gnu.org/licenses/gpl-3.0.en.html)

    Copyright (C) 2016 Yaroslav Pronin <proninyaroslav@mail.ru>
    This file is part of LibreTorrent.
    LibreTorrent is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.
    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.
    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <http://www.gnu.org/licenses/>.
