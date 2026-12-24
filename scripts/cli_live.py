import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import time
import urllib.request


def run(launcher):
    key = secrets.token_urlsafe(24)
    env = {k: v for k, v in os.environ.items() if not k.startswith('GEMINI_')}
    env['GEMINI_API_KEYS'] = key
    cmd = [str(launcher), '--host=127.0.0.1', '--port=0', '--require-auth',
           '--timeout=35', '--language=pt-BR', '--rate-limit-requests=4', '--rate-limit-window=30']
    with tempfile.TemporaryFile() as log:
        proc = subprocess.Popen(cmd, env=env, stdout=log, stderr=log)
        try:
            deadline = time.monotonic() + 8
            while True:
                log.seek(0)
                found = re.search(rb'Gemel Kotlin: 127\.0\.0\.1:(\d+)', log.read())
                if found:
                    break
                if proc.poll() is not None or time.monotonic() >= deadline:
                    raise RuntimeError('CLI did not start on loopback')
                time.sleep(0.05)
            base = 'http://127.0.0.1:' + found.group(1).decode('ascii')
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            def request(path, value=None):
                body = None if value is None else json.dumps(value).encode('utf-8')
                head = {'Authorization': 'Bearer ' + key, 'Content-Type': 'application/json'}
                with opener.open(urllib.request.Request(base + path, data=body, headers=head), timeout=42) as response:
                    if response.status != 200:
                        raise RuntimeError('Expected HTTP 200')
                    return json.load(response)
            if request('/healthz') != {'status': 'ok'}:
                raise AssertionError('Unexpected health response')
            if not any(entry['id'] == 'auto' for entry in request('/v1/models')['data']):
                raise AssertionError('Live catalog did not offer auto')
            result = request('/v1/chat/completions', {
                'model': 'auto', 'messages': [{'role': 'user', 'content': 'Reply only with the code 93804.'}]})
            if not re.search(r'\b93804\b', result['choices'][0]['message']['content']):
                raise AssertionError('Expected the synthetic marker in the live reply')
            print('PASS CLI installDist: loopback health, authenticated live catalog and Gemini reply with synthetic marker 93804')
        finally:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()


if __name__ == '__main__':
    if len(sys.argv) != 2:
        raise SystemExit('Usage: python scripts/cli_live.py /path/to/gemel-kotlin')
    run(Path(sys.argv[1]).resolve(strict=True))
