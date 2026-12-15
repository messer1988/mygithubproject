import json, os, subprocess, pathlib, sys, re

scenario = os.getenv('SCENARIO', 'HEALTHCHECK')
report = []

def record(name, state, detail):
    report.append(dict(check=name, status=state, detail=detail))
    print(f'[{state}] {name}: {detail}', flush=True)

def run(name, args, warning=False, show=True):
    try:
        p = subprocess.run(args, capture_output=True, text=True, timeout=45)
        if p.returncode:
            record(name, 'WARN' if warning else 'FAIL', (p.stderr or p.stdout)[-2000:])
            return None
        record(name, 'PASS', p.stdout.strip()[-6000:] if show else 'OK')
        return p.stdout
    except (OSError, subprocess.TimeoutExpired) as e:
        record(name, 'WARN' if warning else 'FAIL', str(e))
        return None

k = [os.getenv('KUBECTL', 'kubectl'), '--request-timeout=15s']
def objects(kind, namespaced=True):
    out = run('List '+kind, k+['get',kind]+(['-A'] if namespaced else [])+['-o','json'], show=False)
    return json.loads(out)['items'] if out else []

def health():
    run('API ready', k+['get','--raw=/readyz?verbose'])
    for n in objects('nodes',False):
        conditions = {c['type']:c['status'] for c in n['status'].get('conditions',[])}
        ok = conditions.get('Ready')=='True' and not any(conditions.get(x)=='True' for x in ('DiskPressure','MemoryPressure','PIDPressure','NetworkUnavailable'))
        record(n['metadata']['name'], 'PASS' if ok else 'FAIL', str(conditions))
    for p in objects('pods'):
        m,s=p['metadata'],p.get('status',{})
        if m.get('deletionTimestamp') or s.get('phase')=='Succeeded': continue
        ready=any(c['type']=='Ready' and c['status']=='True' for c in s.get('conditions',[]))
        reasons=[c.get('state',{}).get('waiting',{}).get('reason','') for c in s.get('containerStatuses',[])+s.get('initContainerStatuses',[])]
        record(m['namespace']+'/'+m['name'], 'PASS' if ready else 'FAIL', s.get('phase','Unknown')+' '+ ' '.join(filter(None,reasons)))

def resources():
    for kind,desired,actual in [('deployments','replicas','availableReplicas'),('statefulsets','replicas','readyReplicas'),('daemonsets','desiredNumberScheduled','numberReady')]:
        for o in objects(kind):
            s=o.get('status',{}); d=(s if kind=='daemonsets' else o['spec']).get(desired,1); a=s.get(actual,0)
            record(kind+'/'+o['metadata']['namespace']+'/'+o['metadata']['name'],'PASS' if a>=d else 'FAIL',f'{a}/{d}')
    for o in objects('persistentvolumeclaims'):
        phase=o.get('status',{}).get('phase','Unknown'); record('PVC/'+o['metadata']['namespace']+'/'+o['metadata']['name'],'PASS' if phase=='Bound' else 'WARN',phase)
    for kind in ['pv','jobs','hpa','endpointslices','events']:
        run(kind,k+['get',kind]+([] if kind=='pv' else ['-A']),warning=True)
    run('CPU/RAM nodes',k+['top','nodes'],warning=True)
    run('CPU/RAM pods',k+['top','pods','-A'],warning=True)
    run('Helm releases',[os.getenv('HELM','helm'),'list','-A','--all'])
    run('Istio analyze',['istioctl','analyze','-A'],warning=True)
    run('Envoy status',['istioctl','proxy-status'],warning=True)
    for component in ['kube-scheduler','kube-controller-manager']:
        run(component+' logs',k+['logs','-n','kube-system','-l','component='+component,'--since=10m','--tail=50'],warning=True)

def certs():
    run('Minikube certificates',['minikube','ssh','--','sudo sh -c \'p=$(find /var/lib/minikube/binaries -name kubeadm -type f | head -1); "$p" certs check-expiration --cert-dir=/var/lib/minikube/certs\''])
    for component in ['scheduler','controller-manager']:
        run(component+' authentication',['minikube','ssh','--',f'''sudo sh -c 'p=$(find /var/lib/minikube/binaries -name kubectl -type f | head -1); "$p" --request-timeout=10s --kubeconfig=/etc/kubernetes/{component}.conf get --raw=/api' '''])
    import base64
    out=run('TLS certificate read',k+['get','secret','nginx-tls','-n','istio-system','-o','jsonpath={.data.tls\\.crt}'],show=False)
    if out:
        try:
            pem=base64.b64decode(out); days=int(os.getenv('CERT_WARNING_DAYS','30'))
            for threshold in [7,days]:
                p=subprocess.run(['openssl','x509','-noout','-checkend',str(threshold*86400)],input=pem,capture_output=True,timeout=10)
                if p.returncode: record('nginx-tls expiration','FAIL' if threshold==7 else 'WARN',f'Certificate expires within {threshold} days or cannot be parsed'); break
            else: record('nginx-tls expiration','PASS',f'More than {days} days')
        except Exception as e: record('TLS parsing','FAIL',str(e))

def network():
    run('Istio services',k+['get','svc','-n','istio-system'])
    run('HTTPS nginx.local',['curl','--noproxy','*','--fail','--silent','--show-error','--max-time','15','--resolve','nginx.local:443:127.0.0.1','-o','/dev/null','-w','HTTP %{http_code}','https://nginx.local/'])

def credentials():
    run('Kubernetes identity',k+['auth','whoami'])
    for args in [['list','nodes'],['list','pods','-A'],['patch','deployments','-n','default']]:
        run('RBAC '+' '.join(args),k+['auth','can-i']+args)

try:
    if scenario in ('DEPLOY','HEALTHCHECK','FULL_DIAGNOSTICS'): health()
    if scenario=='FULL_DIAGNOSTICS': resources()
    if scenario in ('FULL_DIAGNOSTICS','CERT_CHECK'): certs()
    if scenario in ('FULL_DIAGNOSTICS','NETWORK_CHECK'): network()
    if scenario in ('FULL_DIAGNOSTICS','CREDENTIALS_CHECK'): credentials()
except Exception as e: record('Diagnostics engine','FAIL',str(e))
finally:
    path=pathlib.Path('diagnostics/reports'); path.mkdir(parents=True,exist_ok=True)
    (path/'report.json').write_text(json.dumps(report,indent=2,ensure_ascii=False))
    (path/'report.txt').write_text('\n'.join(f"[{r['status']}] {r['check']}: {r['detail']}" for r in report))
sys.exit(2 if any(r['status']=='FAIL' for r in report) else 1 if any(r['status']=='WARN' for r in report) else 0)