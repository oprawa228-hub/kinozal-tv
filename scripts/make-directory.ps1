param([switch] $Refresh)
$ErrorActionPreference = 'Stop'
$datasets = @(
    'SELECT ?item ?channel ?name ?label (MAX(?n) AS ?count) WHERE { ?item wdt:P2397 ?channel ; rdfs:label ?name ; p:P8687 ?social . FILTER(LANG(?name) = "ru") ?social pq:P2397 ?channel ; ps:P8687 ?n . FILTER(?n > 10000) VALUES ?related {wdt:P27 wdt:P17 wdt:P495 wdt:P407 wdt:P1412} VALUES ?country {wd:Q159 wd:Q7737 wd:Q212 wd:Q184 wd:Q232} ?item ?related ?country . OPTIONAL {?item rdfs:label ?label . FILTER(LANG(?label) = "en") } } GROUP BY ?item ?channel ?name ?label ORDER BY DESC(?count) LIMIT 700',
    'SELECT ?item ?channel ?name ?label (MAX(?n) AS ?count) WHERE { ?item wdt:P2397 ?channel ; rdfs:label ?name ; p:P8687 ?social . FILTER(LANG(?name) = "ru") ?social pq:P2397 ?channel ; ps:P8687 ?n . FILTER(?n > 500000) OPTIONAL {?item rdfs:label ?label . FILTER(LANG(?label) = "en") } } GROUP BY ?item ?channel ?name ?label ORDER BY DESC(?count) LIMIT 1200'
)
$ua='KinozalTV/0.4 (https://github.com/oprawa228-hub/kinozal-tv; Android TV app)'
$files = @('wd-europe.txt','wd-channels.txt')
if ($Refresh) {
    for ($i=0; $i -lt $files.Count; $i++) {
        $url="https://query-next.wikidata.org/sparql?format=json&query=$([uri]::EscapeDataString($datasets[$i]))"
        $data = Invoke-RestMethod -Uri $url -UserAgent $ua -TimeoutSec 30
        if (!$data.results.bindings) { throw 'No Wikidata results' }
        $data.results.bindings | ForEach-Object {"$($_.name.value)|$($_.label.value)|$($_.channel.value)|$($_.count.value)"} | Set-Content -LiteralPath (Join-Path $PSScriptRoot $files[$i]) -Encoding utf8NoBOM
    }
}
$index = [Collections.Specialized.OrderedDictionary]::new([StringComparer]::Ordinal)
foreach ($file in $files) {
    Get-Content -LiteralPath (Join-Path $PSScriptRoot $file) -Encoding utf8 | ForEach-Object {
        $cols = $_ -split '\|'
        if ($cols.Count -eq 4 -and $cols[2] -cmatch '^UC[A-Za-z0-9_-]{22}$') {
            $id = $cols[2]
            if (-not $index.Contains($id)) { $index.Add($id, @()) }
            foreach ($value in $cols[0..1]) {
                $name = ($value -replace '[\p{C}\s]+',' ').Trim()
                if ($name -and $name.Length -lt 100 -and $index[$id] -notcontains $name) { $index[$id] += $name }
            }
        }
    }
}
$target = Join-Path $PSScriptRoot '../app/src/main/res/raw/catalog_channels.tsv'
$index.Keys | ForEach-Object { if($index[$_].Count -gt 0) { (@($_) + $index[$_]) -join "`t" } } | Set-Content -Encoding utf8NoBOM -LiteralPath $target
Write-Output "Validated IDs: $((Get-Content -LiteralPath $target).Count)"
