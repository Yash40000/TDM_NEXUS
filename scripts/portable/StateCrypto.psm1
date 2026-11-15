Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# Each 8 MiB chunk has its own AES-256-GCM tag. The header and chunk index are
# authenticated as associated data, so truncated or reordered bundles fail closed.
$script:Magic = [Text.Encoding]::ASCII.GetBytes('SCENARA-STATE-V1')
$script:ChunkSize = 8 * 1024 * 1024

function Read-StateKey([string]$Path) {
    if (!(Test-Path -LiteralPath $Path -PathType Leaf)) { throw "Recovery key file is missing: $Path" }
    $key = [Convert]::FromBase64String(([IO.File]::ReadAllText($Path)).Trim())
    if ($key.Length -ne 32) { throw 'Recovery key must contain exactly 32 random bytes.' }
    return ,$key
}

function New-StateKey([string]$Path) {
    if (Test-Path -LiteralPath $Path) { throw "Refusing to replace an existing recovery key: $Path" }
    [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($Path))) | Out-Null
    $key = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
    [IO.File]::WriteAllText($Path, [Convert]::ToBase64String($key), [Text.UTF8Encoding]::new($false))
    return ,$key
}

function State-Header([long]$Length, [int]$ChunkSize, [byte[]]$Prefix) {
    $bytes = [byte[]]::new(36)
    [Array]::Copy($script:Magic, 0, $bytes, 0, 16)
    [Array]::Copy([BitConverter]::GetBytes($Length), 0, $bytes, 16, 8)
    [Array]::Copy([BitConverter]::GetBytes($ChunkSize), 0, $bytes, 24, 4)
    [Array]::Copy($Prefix, 0, $bytes, 28, 8)
    return ,$bytes
}

function State-Nonce([byte[]]$Prefix, [uint32]$Index) {
    $nonce = [byte[]]::new(12)
    [Array]::Copy($Prefix, 0, $nonce, 0, 8)
    [Array]::Copy([BitConverter]::GetBytes($Index), 0, $nonce, 8, 4)
    return ,$nonce
}

function State-Aad([byte[]]$Header, [uint32]$Index) {
    $aad = [byte[]]::new(40)
    [Array]::Copy($Header, 0, $aad, 0, 36)
    [Array]::Copy([BitConverter]::GetBytes($Index), 0, $aad, 36, 4)
    return ,$aad
}

function Protect-StateFile([string]$InputPath, [string]$OutputPath, [byte[]]$Key) {
    if ($Key.Length -ne 32) { throw 'AES-256 requires a 32-byte key.' }
    if (Test-Path -LiteralPath $OutputPath) { throw "Refusing to overwrite bundle: $OutputPath" }
    $input = [IO.File]::OpenRead($InputPath)
    try {
        $prefix = [Security.Cryptography.RandomNumberGenerator]::GetBytes(8)
        $header = State-Header $input.Length $script:ChunkSize $prefix
        $output = [IO.File]::Create($OutputPath)
        try {
            $output.Write($header, 0, $header.Length)
            $aes = [Security.Cryptography.AesGcm]::new($Key, 16)
            try {
                [uint32]$index = 0
                while ($input.Position -lt $input.Length) {
                    $size = [int][Math]::Min($script:ChunkSize, $input.Length - $input.Position)
                    $plain = [byte[]]::new($size)
                    $input.ReadExactly($plain, 0, $size)
                    $cipher = [byte[]]::new($size)
                    $tag = [byte[]]::new(16)
                    $aes.Encrypt((State-Nonce $prefix $index), $plain, $cipher, $tag,
                        (State-Aad $header $index))
                    $output.Write($tag, 0, $tag.Length)
                    $output.Write($cipher, 0, $cipher.Length)
                    $index++
                }
            } finally { $aes.Dispose() }
        } finally { $output.Dispose() }
    } catch {
        if (Test-Path -LiteralPath $OutputPath) { [IO.File]::Delete($OutputPath) }
        throw
    } finally { $input.Dispose() }
}

function Unprotect-StateFile([string]$InputPath, [string]$OutputPath, [byte[]]$Key) {
    if ($Key.Length -ne 32) { throw 'AES-256 requires a 32-byte key.' }
    if (Test-Path -LiteralPath $OutputPath) { throw "Refusing to overwrite decrypted file: $OutputPath" }
    $input = [IO.File]::OpenRead($InputPath)
    try {
        $header = [byte[]]::new(36)
        $input.ReadExactly($header, 0, $header.Length)
        for ($i = 0; $i -lt 16; $i++) {
            if ($header[$i] -ne $script:Magic[$i]) { throw 'Unsupported portable state format.' }
        }
        $length = [BitConverter]::ToInt64($header, 16)
        $size = [BitConverter]::ToInt32($header, 24)
        if ($length -lt 0 -or $size -ne $script:ChunkSize) { throw 'Invalid portable state header.' }
        $prefix = [byte[]]::new(8)
        [Array]::Copy($header, 28, $prefix, 0, 8)
        $output = [IO.File]::Create($OutputPath)
        try {
            $aes = [Security.Cryptography.AesGcm]::new($Key, 16)
            try {
                [uint32]$index = 0
                [long]$remaining = $length
                while ($remaining -gt 0) {
                    $chunk = [int][Math]::Min($size, $remaining)
                    $tag = [byte[]]::new(16)
                    $cipher = [byte[]]::new($chunk)
                    $plain = [byte[]]::new($chunk)
                    $input.ReadExactly($tag, 0, 16)
                    $input.ReadExactly($cipher, 0, $chunk)
                    $aes.Decrypt((State-Nonce $prefix $index), $cipher, $tag, $plain,
                        (State-Aad $header $index))
                    $output.Write($plain, 0, $chunk)
                    $remaining -= $chunk
                    $index++
                }
                if ($input.Position -ne $input.Length) { throw 'Portable state has unexpected trailing bytes.' }
            } finally { $aes.Dispose() }
        } finally { $output.Dispose() }
    } catch {
        if (Test-Path -LiteralPath $OutputPath) { [IO.File]::Delete($OutputPath) }
        throw
    } finally { $input.Dispose() }
}

Export-ModuleMember -Function Read-StateKey, New-StateKey, Protect-StateFile, Unprotect-StateFile
