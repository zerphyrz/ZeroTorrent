"""Lets ZeroTor solve YouTube's JavaScript challenges in the WebView of the phone.

The WebView compiles JavaScript, while QuickJS only interprets it, which takes very long on phones.
If anything goes wrong here, yt-dlp goes on with QuickJS.
"""
import socket

from yt_dlp.extractor.youtube.jsc._builtin.ejs import EJSBaseJCP
from yt_dlp.extractor.youtube.jsc.provider import (
    JsChallengeProviderRejectedRequest,
    register_preference,
    register_provider,
)

TIMEOUT = 75


@register_provider
class ZeroTorJCP(EJSBaseJCP):
    PROVIDER_NAME = 'zerotor'
    PROVIDER_VERSION = '1.0.0'
    JS_RUNTIME_NAME = 'WebView'
    # The next video with the same player needs neither the download nor the analysis
    _ENABLE_PREPROCESSED_PLAYER_CACHE = True

    @property
    def _socket(self):
        return next(iter(self._configuration_arg('socket', casesense=True)), None)

    def is_available(self, /):
        return self._available and bool(self._socket)

    def _run_js_runtime(self, stdin, /):
        try:
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
                s.settimeout(TIMEOUT)
                s.connect('\0' + self._socket)
                s.sendall(stdin.encode())
                s.shutdown(socket.SHUT_WR)
                with s.makefile('rb') as f:
                    answer = f.read().decode()
        except (OSError, ValueError) as e:
            self._available = False
            raise JsChallengeProviderRejectedRequest(f'WebView: {e}') from e
        if not answer.startswith('+'):
            self._available = False
            raise JsChallengeProviderRejectedRequest(f'WebView: {answer[1:] or "no answer"}')
        return answer[1:]


@register_preference(ZeroTorJCP)
def preference(provider, requests):
    return 5000
