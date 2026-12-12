// No web page or downloaded script is executed. The network adapter is restricted by the app.
import OAuth2 from './node_modules/youtubei.js/dist/src/core/OAuth2.js';
import { Platform } from './node_modules/youtubei.js/dist/src/utils/Utils.js';

globalThis.console = Object.freeze({log(){},warn(){},info(){},debug(){},error(){}});
globalThis.URL = class URL {
    constructor(path, base) { this.href = path.startsWith('https://') ? path : base + path; }
    toString() { return this.href; }
};
let poll, result, wait, replacement;
globalThis.setInterval = (callback,ms) => { poll=callback; wait=Math.max(ms,5000); return 1; };
globalThis.clearInterval = () => { poll=null; };
Platform.load({uuidv4:()=>newDeviceId()});

async function fetchResource(input,init={}) {
    const link=String(input);
    let payload=init.body || '';
    // This application does not request the optional paid-content scope.
    if(link.endsWith('/device/code')){
        const form=JSON.parse(payload);
        form.scope='http://gdata.youtube.com';
        payload=JSON.stringify(form);
    }
    const raw=await send(link, payload);
    const status=Number(raw.slice(0,3)), body=raw.slice(3);
    if(status===429 || status>=500) throw Error('network');
    // Inspect token errors even when OAuth2 rejects the HTTP status before reading json().
    if(link.endsWith('/o/oauth2/token')) {
        const obj=JSON.parse(body);
        if(status===200 && typeof obj.refresh_token==='string') replacement=obj.refresh_token;
        if(obj.error==='slow_down') wait+=5000;
        if(obj.error==='invalid_grant') result={issue:'REVOKED'};
        if(obj.error==='expired_token') result={issue:'EXPIRED'};
        if(obj.error==='access_denied') result={issue:'DENIED'};
    }
    return {ok:status===200,status, text:()=>body, json:()=>JSON.parse(body)};
}

const oauth=new OAuth2({
    http:{
        fetch_function:fetchResource,
        fetch:(path,opts)=>fetchResource(new URL(path,opts.baseURL))
    },
    emit(type,data) {
        if(type==='auth-pending') result={
            address:data.verification_url, code:data.user_code, seconds:data.expires_in
        };
        if(type==='auth-error') result ||= {issue:'UNAVAILABLE'};
        if(type==='auth' || type==='update-credentials') {
            const c=data.credentials;
            result={access:c.access_token,refresh:replacement || c.refresh_token,until:Date.parse(c.expiry_date)};
        }
    }
});

globalThis.step=async function(action) {
    result=null;
    replacement=null;
    try {
        if(action==='start') await oauth.init();
        else if(action==='refresh') {
            oauth.setTokens({access_token:'expired',refresh_token:readSession(),expiry_date:new Date(0).toISOString()});
            await oauth.refreshAccessToken();
        }
        else if(action==='poll' && poll) await poll();
        else throw Error('unsupported');
    } catch { result ||= {issue:'UNAVAILABLE'}; }
    return JSON.stringify({...result,wait});
};
