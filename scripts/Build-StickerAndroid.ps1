param([ValidateRange(1,16)][int]$Jobs = 4)
$ErrorActionPreference = 'Stop'
$stickerRoot = Split-Path -Parent $PSScriptRoot
$pins = Get-Content -Raw -LiteralPath (Join-Path $stickerRoot 'native/stickers/sources.json') | ConvertFrom-Json
$renderer = Join-Path $stickerRoot '.native/sticker-rlottie'
function Run([string]$exe, [string[]]$arguments) {
    & $exe @arguments
    if ($LASTEXITCODE -ne 0) { throw "Sticker renderer command failed: $exe" }
}
if (!(Test-Path -LiteralPath $renderer)) {
    Run 'git' @('clone','--no-checkout',$pins.rlottie.url,$renderer)
    Run 'git' @('-C',$renderer,'checkout','--detach',$pins.rlottie.commit)
}
if ((& git -C $renderer rev-parse HEAD).Trim() -ne $pins.rlottie.commit) { throw 'Sticker rlottie source pin mismatch.' }
$vpxSource = Join-Path $stickerRoot '.native/telegram-x-calls/app/jni/third_party/libvpx'
if ((& git -C $vpxSource rev-parse HEAD).Trim() -ne $pins.libvpx.commit) { throw 'Existing libvpx source pin mismatch.' }
$archive = Join-Path $stickerRoot $pins.libvpx.archive
if (!(Test-Path -LiteralPath $archive)) { throw 'The existing source-built arm64 libvpx archive is required. No tgcalls/WebRTC build is performed here.' }
$ndk = Join-Path $stickerRoot '.native/android-ndk-r28c'
if (!(Select-String -LiteralPath (Join-Path $ndk 'source.properties') -Pattern $pins.ndk -SimpleMatch -Quiet)) { throw 'Unexpected NDK revision.' }
$build = Join-Path $stickerRoot '.native/stickers-arm64'
Run 'cmake' @('-S',(Join-Path $stickerRoot 'native/stickers'),'-B',$build,'-G','Ninja',"-DCMAKE_TOOLCHAIN_FILE=$ndk/build/cmake/android.toolchain.cmake",'-DANDROID_ABI=arm64-v8a','-DANDROID_PLATFORM=android-29','-DANDROID_STL=c++_static','-DCMAKE_BUILD_TYPE=Release')
Run 'cmake' @('--build',$build,'--target','default_stickers','-j',"$Jobs")
$output = Join-Path $stickerRoot 'app/build/generated/stickerJni/arm64-v8a'
New-Item -ItemType Directory -Force -Path $output | Out-Null
$library = Join-Path $output 'libdefault_stickers.so'
Copy-Item -LiteralPath (Join-Path $build 'libdefault_stickers.so') -Destination $library -Force
Run (Join-Path $ndk 'toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe') @('--strip-unneeded',$library)
@{ abi = $pins.abi; sha256 = (Get-FileHash -LiteralPath $library -Algorithm SHA256).Hash.ToLowerInvariant(); vpxArchiveSha256 = (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant(); sources = $pins } |
    ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $stickerRoot 'native/stickers-manifest.json') -Encoding utf8
$licenses = Join-Path $stickerRoot 'app/build/generated/stickerAssets/sticker-licenses'
New-Item -ItemType Directory -Force -Path $licenses | Out-Null
Copy-Item -LiteralPath (Join-Path $renderer 'COPYING') -Destination (Join-Path $licenses 'rlottie-COPYING.txt') -Force
foreach ($name in @('LICENSE','PATENTS','AUTHORS')) { Copy-Item -LiteralPath (Join-Path $vpxSource $name) -Destination (Join-Path $licenses "libvpx-$name.txt") -Force }
Copy-Item -LiteralPath (Join-Path $stickerRoot 'native/stickers/sources.json') -Destination $licenses -Force
Write-Output 'Built the isolated arm64 sticker renderer. tgcalls/WebRTC were not rebuilt.'
