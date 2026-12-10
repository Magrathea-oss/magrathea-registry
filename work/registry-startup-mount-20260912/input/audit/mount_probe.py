#!/usr/bin/env python3
"""Configuration-only variant of the executable in /tmp. No source changes.
Adds two hosted instances selecting the same abstract profile, with native-path
aliases different from IDs. Also tests startup acceptance of duplicate IDs and
missing proxy dependencies. Java entries must remain byte-identical.
"""
import hashlib, json, pathlib, re, shutil, subprocess, time, urllib.request, urllib.error, zipfile
OUT = pathlib.Path(__file__).parent
ROOT = pathlib.Path('/home/paperboy/workspace/projects/magrathea/registry')
source = ROOT/'bootstrap-application/target/bootstrap-application-0.1.0-SNAPSHOT-executable.jar'
copy = OUT/'configuration-audit.jar'
shutil.copyfile(source, copy)
profiles = {
    'audit-one': ('audit-one','public-one','hosted'),
    'audit-two': ('audit-two','public-two','hosted'),
    'collision-a': ('audit-collision','collision-first','hosted'),
    'collision-b': ('audit-collision','collision-second','hosted'),
    'missing-proxy-inputs': ('audit-proxy','proxy-path','proxy'),
}
with zipfile.ZipFile(copy, 'a') as jar:
    for file, (id, path, kind) in profiles.items():
        content = f'id: {id}\nkind: concrete\nrepository-kind: {kind}\nnative-path: {path}\ninherits: [docker-hosted]\n'
        jar.writestr('BOOT-INF/classes/profiles/'+file+'.yaml', content)
with zipfile.ZipFile(source) as before, zipfile.ZipFile(copy) as after:
    changed = [name for name in before.namelist() if before.read(name) != after.read(name)]
    if changed: raise RuntimeError('unexpected archive mutations: '+str(changed))
records = [{'kind':'archive-variant','source':str(source),'copy':str(copy),
    'sourceSha256':hashlib.sha256(source.read_bytes()).hexdigest(),
    'copySha256':hashlib.sha256(copy.read_bytes()).hexdigest(),
    'changedExistingEntries':changed,'addedProfileConfigs':profiles}]
logpath = OUT/'mount-app.log'
proc = None
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
try:
    with logpath.open('wb') as log:
        proc = subprocess.Popen(['/usr/lib/jvm/java-21-openjdk/bin/java','-jar',str(copy),
            '--server.port=0','--server.address=127.0.0.1','--registry.data-dir='+str(OUT/'mount-data')],
            cwd=OUT, stdout=log, stderr=subprocess.STDOUT)
        for _ in range(300):
            text = logpath.read_text(errors='replace')
            match = re.search(r'Netty started on port (\d+)', text)
            if match: break
            if proc.poll() is not None: raise RuntimeError('startup failed: '+text[-3000:])
            time.sleep(.1)
        else: raise RuntimeError('startup timeout')
        records.append({'kind':'startup','mountedLog':[line for line in text.splitlines() if 'Mounted ' in line]})
        base = 'http://127.0.0.1:'+match.group(1)
        for label, path in [('first-via-id','/v2/audit-one/sample/blobs/uploads/'),
                            ('second-via-id','/v2/audit-two/sample/blobs/uploads/'),
                            ('first-via-native-path','/v2/public-one/sample/blobs/uploads/'),
                            ('second-via-native-path','/v2/public-two/sample/blobs/uploads/'),
                            ('proxy-mounted-without-dependencies','/v2/audit-proxy/sample/blobs/uploads/')]:
            request = urllib.request.Request(base+path, method='POST',data=b'')
            try: response = opener.open(request,timeout=15)
            except urllib.error.HTTPError as e: response = e
            with response:
                records.append({'label':label,'path':path,'status':response.status,
                    'body':response.read().decode('utf8'),'headers':dict(response.headers.items())})
                print(label,response.status,flush=True)
finally:
    if proc and proc.poll() is None:
        proc.terminate()
        try: proc.wait(timeout=20)
        except subprocess.TimeoutExpired: proc.kill(); proc.wait(timeout=10)
    (OUT/'mount-results.json').write_text(json.dumps(records,indent=2))
