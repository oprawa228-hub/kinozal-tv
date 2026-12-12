// Offline contract check for the packaged OAuth bridge. Run with node auth/simulation.mjs.
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';

const path = new URL('../app/build/generated/login/tv-login.js', import.meta.url);
const original = readFileSync(path, 'utf8');
const marker = 'async getClientID(){';
if (original.split(marker).length !== 2) throw Error('Cannot isolate client discovery');
// Bypass discovery with fictional data in memory. Keep the actual poll, update and event handlers.
const source = original.replace(marker, marker +
    'return {client_id:"offline-fixture",client_secret:"offline-placeholder"};');
const fakeAccess = 'synthetic-access-0001';
const fakeRefresh = 'synthetic-refresh-0001';
const rotated = 'synthetic-refresh-0002';
const renewed = 'synthetic-access-0002';
const device = {verification_url:'https://www.google.com/device', user_code:'TEST-ONLY',
    expires_in:600, interval:5, device_code:'fictional-device-0001'};
const login = {access_token:fakeAccess,refresh_token:fakeRefresh,expires_in:3600,token_type:'Bearer'};
const update = {access_token:renewed,expires_in:3600,token_type:'Bearer'};

function check(condition, name) {
    if (!condition) throw Error(name);
    process.stdout.write('PASS ' + name + '\n');
}
function engine(replies) {
    let mismatch = false;
    const context = {
        newDeviceId:()=> '00000000-0000-4000-8000-000000000000',
        readSession:()=> fakeRefresh,
        send(url, payload) {
            const row = replies.shift();
            const endpoint = row?.[0] === 'start' ? 'device/code' : 'token';
            const body = JSON.parse(payload);
            if (!row || url !== 'https://www.youtube.com/o/oauth2/' + endpoint ||
                row[0] === 'poll' && body.code !== device.device_code ||
                row[0] === 'refresh' && body.refresh_token !== fakeRefresh) {
                mismatch = true;
                return '503{}';
            }
            return String(row[1]) + JSON.stringify(row[2]);
        }
    };
    runInNewContext(source, context, {timeout:1500,contextCodeGeneration:{strings:false,wasm:false}});
    return async action => {
        const response = JSON.parse(await context.step(action));
        if (mismatch) throw Error('Unexpected request in ' + action);
        return response;
    };
}

function valid(value) {
    return typeof value === 'string' && /^[!-~]{12,8192}$/.test(value);
}
function active(value, expected) {
    return value.access === expected && valid(value.access) && valid(value.refresh) &&
        Number.isFinite(value.until) && value.until > Date.now() + 30000;
}

async function simulate() {
    const poll = engine([['start',200,device],['poll',400,{error:'authorization_pending'}],
        ['poll',400,{error:'slow_down'}],['poll',200,login]]);
    const challenge = await poll('start');
    check(challenge.code === device.user_code && challenge.address === device.verification_url &&
        challenge.seconds === 600 && challenge.wait === 5000,'device response');
    const pending = await poll('poll');
    check(!pending.issue && !pending.access && pending.wait === 5000,'pending');
    const slow = await poll('poll');
    check(!slow.issue && !slow.access && slow.wait === 10000,'slow_down');
    const credentials = await poll('poll');
    check(active(credentials,fakeAccess) && credentials.refresh === fakeRefresh,'successful poll');
    const refresh = data => engine([['refresh',200,data]])('refresh');
    const next = await refresh(update);
    check(active(next,renewed) && next.refresh === fakeRefresh,'refresh without rotation');
    const changed = await refresh({...update,refresh_token:rotated});
    check(active(changed,renewed),'access renewed with rotation');
    check(changed.refresh === rotated,'store rotated refresh');
    const revoked = await engine([['refresh',400,{error:'invalid_grant'}]])('refresh');
    check(revoked.issue === 'REVOKED','HTTP 400 invalid_grant recognized');
    for (const [error,issue] of [['access_denied','DENIED'],['expired_token','EXPIRED']]) {
        const denied = engine([['start',200,device],['poll',400,{error}]]);
        await denied('start');
        check((await denied('poll')).issue === issue,error);
    }
}
simulate().catch(() => {
    process.stderr.write('FAIL bridge simulation. Request and response data suppressed.\n');
    process.exitCode = 1;
});
