import argparse
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import tempfile
import time
import urllib.request

def normalized_calls(calls):
    return [
        {'name': item['function']['name'], 'arguments': json.loads(item['function']['arguments'])}
        for item in calls
    ]


def verify_exchange(launcher, fixture, output_path):
    scenario = fixture['nested_tools']
    key = secrets.token_urlsafe(24)
    env = {k: v for k, v in os.environ.items() if not k.startswith('GEMINI_')}
    env['GEMINI_API_KEYS'] = key
    options = [str(launcher), '--host=127.0.0.1', '--port=0', '--require-auth', '--timeout=40', '--language=pt-BR']
    with tempfile.TemporaryFile() as log:
        proc = subprocess.Popen(options, env=env, stdout=log, stderr=log)
        try:
            deadline = time.monotonic() + 8
            while True:
                log.seek(0)
                found = re.search(rb'Gemel Kotlin: 127\.0\.0\.1:(\d+)', log.read())
                if found: break
                if proc.poll() is not None or time.monotonic() >= deadline: raise RuntimeError('CLI did not start on loopback')
                time.sleep(0.05)
            base = 'http://127.0.0.1:' + found.group(1).decode('ascii')
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            headers = {'Authorization':'Bearer '+key,'Content-Type':'application/json'}
            def complete(body):
                req = urllib.request.Request(base+'/v1/chat/completions',data=json.dumps(body).encode('utf-8'),headers=headers)
                with opener.open(req,timeout=47) as response:
                    return json.load(response)['choices'][0]
            initial = dict(scenario['initial'], messages=[{'role':'user','content':
                'Synthetic serialization test. Do not execute tools. Copy the two envelopes below exactly, '
                'with no extra text, preserving order, names, types and values:\n'+scenario['wire']}])
            first = complete(initial)
            data = {'first':first}
            output_path.write_text(json.dumps(data,ensure_ascii=False),encoding='utf-8')
            calls = first['message'].get('tool_calls',[])
            expected = {item['name']:item['arguments'] for item in scenario['proposals']}
            actual = normalized_calls(calls)
            if first['finish_reason'] != 'tool_calls' or len(calls) != 2 or {p['name']:p['arguments'] for p in actual} != expected:
                raise AssertionError('Gemini did not produce the two expected proposals')
            by_name = {t['function']['name']:t for t in calls}
            if len({c['id'] for c in calls}) != 2:
                raise AssertionError('expected two distinct tool-call IDs')
            if [entry['name'] for entry in actual] != [item['name'] for item in scenario['proposals']]:
                raise AssertionError('expected proposal order from the synthetic request')
            # The fixture checks known values, then does arithmetic locally. It never dispatches a tool.
            total = sum(i['quantidade'] for i in expected['calcular_lote']['lote']['itens'])
            code = expected['rotular_status']['status']['codigo']
            continuation = {'model':'auto','tool_choice':'none','messages':initial['messages'] + [
                {'role':'assistant','content':[{'type':'text','text':'These are two synthetic proposals.'}], 'tool_calls':calls},
                {'role':'tool','tool_call_id':by_name['rotular_status']['id'],'content':[
                    {'type':'text','text':f'Calculated status: {code}.'},{'type':'output_text','text':'Test code: 73853.'}]},
                {'role':'tool','tool_call_id':by_name['calcular_lote']['id'],'content':[
                    {'type':'text','text':f'Calculated total: {total}.'}]},
                {'role':'user','content':'Using the two results above, state the total, status and test code in one sentence. Keep the status value as written. Do not invent values.'},
            ]}
            second = complete(continuation)
            data.update({'second':second, 'continuation':continuation})
            output_path.write_text(json.dumps(data,ensure_ascii=False),encoding='utf-8')
            text = second['message']['content']
            if second['finish_reason'] != 'stop' or not all(re.search(pat,text,re.IGNORECASE) for pat in (r'\b7\b',r'\bativo\b',r'\b73853\b')):
                raise AssertionError('Gemini reply did not use all three synthetic continuation values')
            print('PASS LIVE HTTP: two nested proposals, then multipart results in reverse tool order and final 7 / ativo / 73853')
            return data
        finally:
            proc.terminate()
            try: proc.wait(timeout=5)
            except subprocess.TimeoutExpired: proc.kill(); proc.wait()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description='Runs two normal requests with synthetic tool proposals, never executing a tool.')
    parser.add_argument('launcher',type=Path)
    parser.add_argument('fixture',type=Path)
    parser.add_argument('output',type=Path)
    opts = parser.parse_args()
    fixture = json.loads(opts.fixture.read_text(encoding='utf-8'))
    verify_exchange(opts.launcher.resolve(strict=True),fixture,opts.output)
