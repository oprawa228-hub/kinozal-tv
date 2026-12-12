import {build} from 'esbuild';
const result = await build({
    entryPoints: ['tv.js'], format:'iife', bundle:true, platform:'neutral',
    mainFields:['module','main'], target:'es2020', treeShaking:true,
    outfile:process.argv[2] || '../app/build/generated/login/tv-login.js',
    minify:true, legalComments:'inline', metafile:true,
    plugins:[{
        name:'oauth-only',
        setup(b) {
            // Project the public OAuth-related exports only. Omit general player/client
            // constants, headers, the package manifest and parser code from the APK.
            b.onLoad({filter:/utils[\\/]Constants\.js$/}, async args => {
                const {pathToFileURL} = await import('node:url');
                const {URLS, OAUTH}=await import(pathToFileURL(args.path));
                const oauth=JSON.stringify(OAUTH,(k,v)=>v instanceof RegExp ? {re:v.source, flags:v.flags} : v);
                return {contents:`export const URLS={YT_BASE:${JSON.stringify(URLS.YT_BASE)}};
                    export const OAUTH=JSON.parse(${JSON.stringify(oauth)},(k,v)=>v&&v.re?new RegExp(v.re,v.flags):v);`};
            });
            b.onLoad({filter:/dist[\\/]package\.json$/}, async args=>{
                const {readFile}=await import('node:fs/promises');
                const {version}=JSON.parse(await readFile(args.path,'utf8'));
                return {contents:JSON.stringify({version}),loader:'json'};
            });
            b.onResolve({filter:/^\.\.?\//}, async args => {
                if(args.pluginData) return;
                const resolved = await b.resolve(args.path, {kind:args.kind,resolveDir:args.resolveDir,pluginData:true});
                if(resolved.errors.length) return;
                return {path:resolved.path,sideEffects:false};
            });
        }
    }]
});
for(const file of Object.values(result.metafile.outputs))
    for(const [name,data] of Object.entries(file.inputs)) if(data.bytesInOutput) console.log(name,data.bytesInOutput);
