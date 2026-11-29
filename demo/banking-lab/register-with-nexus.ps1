param([string]$Url='http://localhost:8088',[string]$Username='admin')
$ErrorActionPreference='Stop'
$uri=[uri]$Url
if($uri.Scheme -ne 'http' -or $uri.Host -notin @('localhost','127.0.0.1')){throw 'This local demo installer only targets a loopback Nexus server'}
$Url=$Url.TrimEnd('/')
$session=New-Object Microsoft.PowerShell.Commands.WebRequestSession
function Api($method,$path,$body=$null){
    $args=@{Method=$method;Uri="$Url$path";WebSession=$session;Headers=@{Origin=$Url};TimeoutSec=90}
    if($null -ne $body){$args.ContentType='application/json';$args.Body=ConvertTo-Json -Depth 30 -InputObject $body}
    $result=Invoke-RestMethod @args
    return $result
}
$secure=Read-Host 'Nexus password (not saved)' -AsSecureString
$credential=New-Object System.Management.Automation.PSCredential($Username,$secure)
$login=@{username=$Username;password=$credential.GetNetworkCredential().Password}
Api POST '/api/auth/login' $login | Out-Null
$login.Clear();$credential=$null;$secure=$null
try{
    $existing=@(Api GET '/api/datasources')
    $sources=@{}
    foreach($role in @('SOURCE','TARGET')){
        $name="Meridian H2 demo $role"
        $found=@($existing | Where-Object name -eq $name)
        if($found.Count -gt 1){throw "Ambiguous existing datasource $name"}
        if($found.Count){$ds=$found[0];if($ds.jdbcUrl -ne 'jdbc:h2:tcp://127.0.0.1:19093/./bank' -or $ds.kind -ne 'H2' -or $ds.role -ne $role){throw "Existing $name was edited; review manually"}}
        else{
            $user=if($role -eq 'SOURCE'){'BANK_READER'}else{'BANK_QA'}
            $password=if($role -eq 'SOURCE'){'fictional-bank-reader'}else{'fictional-bank-qa'}
            $ds=Api POST '/api/datasources' @{name=$name;kind='H2';jdbcUrl='jdbc:h2:tcp://127.0.0.1:19093/./bank';username=$user;password=$password;role=$role;environment='QA';visibility='PRIVATE';tags='meridian,fictional,portable-demo'}
        }
        $check=Api POST "/api/datasources/$($ds.id)/test" @{}
        Write-Host "$name registered as $($ds.id). Connection result: $($check | ConvertTo-Json -Compress)"
        $sources[$role]=$ds
    }
    $name='Meridian Bank - portable Customer 360'
    $architectures=@(Api GET '/api/entity-architectures')
    $saved=@($architectures | Where-Object name -eq $name)
    if($saved.Count){Write-Host "Architecture already exists ($($saved[0].entityId)); retained without overwriting.";return}
    $source=$sources.SOURCE
    $apps=@(
        @{id='meridian-core';label='Core Banking';dataSourceId=$source.id;dataSourceName=$source.name;schema='SOURCE_CORE';tables=@('CUSTOMERS','ACCOUNTS','LOANS')},
        @{id='meridian-cards';label='Card Servicing';dataSourceId=$source.id;dataSourceName=$source.name;schema='SOURCE_CARDS';tables=@('CARDS')},
        @{id='meridian-digital';label='Digital Channels';dataSourceId=$source.id;dataSourceName=$source.name;schema='SOURCE_DIGITAL';tables=@('PROFILES')}
    )
    $rels=@();foreach($edge in @(@('meridian-core','CUSTOMERS','meridian-core','ACCOUNTS','CUSTOMER_ID'),@('meridian-core','CUSTOMERS','meridian-core','LOANS','CUSTOMER_ID'),@('meridian-core','ACCOUNTS','meridian-cards','CARDS','ACCOUNT_ID'),@('meridian-core','CUSTOMERS','meridian-digital','PROFILES','CUSTOMER_ID'))){$rels+=@{id=[guid]::NewGuid().ToString();parentSliceId=$edge[0];parentTable=$edge[1];parentColumn='ID';childSliceId=$edge[2];childTable=$edge[3];childColumn=$edge[4];kind='PARENT_CHILD';source='TOOL_DEFINED';preference='TOOL';q1=$true;q2=$true;enabled=$true}}
    $draft=Api POST '/api/entity-architectures' @{name=$name;description='Fictional H2 banking demo: Core / Cards / Digital. Review field rules and target mappings before publishing.';domain='Banking';root=@{sliceId='meridian-core';table='CUSTOMERS';column='ID'};applications=$apps;relationships=$rels;fieldRules=@();tablePlans=@();layout=@{nodes=@{};groups=@{}};expandedTableIds=@();planMode='PASSTHROUGH';changeReason='Portable demo onboarding; no data runs launched'}
    Write-Host "Created draft architecture $($draft.entityId). Open Entity Architecture to review and publish."
    Write-Host 'QA target schemas: QA_CORE, QA_CARDS, QA_DIGITAL. Normal Nexus governance applies. No masking rules or approval bypasses were installed.'
}finally{Api POST '/api/auth/logout' @{} | Out-Null}
