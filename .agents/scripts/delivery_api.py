import json
import re
import urllib.error
import urllib.parse
import urllib.request

_REPO_RE = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise urllib.error.HTTPError(req.full_url, code, msg, headers, fp)


class Api:
    def __init__(self, repo: str, token: str):
        if not isinstance(repo, str) or not _REPO_RE.fullmatch(repo) or set(repo.split("/")) & {".",".."}:
            raise ValueError("Invalid repository format")
        if not isinstance(token, str) or not token.strip() or any(c in token for c in "\r\n"):
            raise ValueError("Invalid token")
        self.repo = repo
        self._token = token
        self.remaining = None
        self._base = f"https://api.github.com/repos/{repo}/"
        self._opener = urllib.request.build_opener(_NoRedirectHandler())

    def _build_url(self, path: str) -> str:
        if not isinstance(path, str) or path.startswith(("http://", "https://", "/")):
            raise ValueError("Invalid relative path")
        url = urllib.parse.urljoin(self._base, path.lstrip("/"))
        if not url.startswith(self._base):
            raise ValueError("Path escapes repository base")
        return url

    def request(self, path: str, method: str = "GET", data=None):
        url = self._build_url(path)
        body = None
        headers = {
            "Accept": "application/vnd.github+json",
            "Authorization": f"Bearer {self._token}",
            "User-Agent": "delivery-api/1.0",
        }
        if data is not None:
            body = json.dumps(data, ensure_ascii=False).encode("utf-8")
            headers["Content-Type"] = "application/json; charset=utf-8"
        req = urllib.request.Request(url, data=body, headers=headers, method=method.upper())
        self.remaining = None
        try:
            with self._opener.open(req, timeout=20) as resp:
                headers = resp.headers
                left = headers.get("X-RateLimit-Remaining", "")
                if headers.get("X-RateLimit-Resource") == "core" and re.fullmatch("[0-9]{1,10}", left):
                    self.remaining = int(left)
                status = getattr(resp, "status", resp.getcode())
                raw = resp.read()
                if status == 204 or not raw:
                    return None
                return json.loads(raw.decode("utf-8"))
        except urllib.error.HTTPError as err:
            raise RuntimeError(f"GitHub API request failed with HTTP {err.code}") from None
        except urllib.error.URLError:
            raise RuntimeError("GitHub API network error") from None
        except (UnicodeDecodeError, json.JSONDecodeError):
            raise RuntimeError("GitHub API returned invalid JSON") from None

    def pages(self, path: str, key: str = None) -> list:
        parsed = urllib.parse.urlsplit(path)
        base_q = [(k, v) for k, v in urllib.parse.parse_qsl(parsed.query, keep_blank_values=True) if k not in ("per_page", "page")]
        items, total_count, observed = [], None, set()
        for page in range(1, 51):
            query = urllib.parse.urlencode(base_q + [("per_page", "100"), ("page", str(page))])
            page_path = urllib.parse.urlunsplit(("", "", parsed.path, query, ""))
            res = self.request(page_path, method="GET")
            if key is not None:
                if not isinstance(res, dict) or not isinstance(res.get(key), list):
                    raise RuntimeError("Unexpected paginated object structure")
                count = res.get("total_count")
                if type(count) is not int or count < 0 or (total_count is not None and total_count != count):
                    raise RuntimeError("Missing or unstable pagination count")
                total_count = count
                batch = res[key]
                for row in batch:
                    identity = row.get("id") if isinstance(row, dict) else None
                    if type(identity) is not int or identity < 1 or identity in observed:
                        raise RuntimeError("Missing or repeated paginated record")
                    observed.add(identity)
            else:
                if not isinstance(res, list):
                    raise RuntimeError("Unexpected paginated list structure")
                batch = res
            if len(batch) > 100:
                raise RuntimeError("Unexpected response page size")
            items.extend(batch)
            if len(batch) < 100 or len(items) == total_count:
                break
        else:
            raise RuntimeError("Pagination limit of 50 pages exceeded")
        if total_count is not None and total_count != len(items):
            raise RuntimeError("Truncated paginated response")
        return items
