# The Guide's read-along over Bluetooth LE: advertises the bytes it is sent, through Windows' own Bluetooth API.
# In, one per line:  P <hex>  advertise these bytes (replacing the last)  ·  ?  report  ·  S  stop advertising  ·  Q  quit
# Out:  OK (ready)  ·  ON (advertising)  ·  OFF  ·  ERR <why>
$ErrorActionPreference = 'Stop'
function Say([string]$s) { [Console]::Out.WriteLine($s); [Console]::Out.Flush() }
try {
    Add-Type -AssemblyName System.Runtime.WindowsRuntime
    [void][Windows.Devices.Bluetooth.Advertisement.BluetoothLEAdvertisementPublisher, Windows.Devices.Bluetooth, ContentType = WindowsRuntime]
    # PowerShell can't call Add on a WinRT list directly
    $add = [System.Collections.Generic.ICollection[Windows.Devices.Bluetooth.Advertisement.BluetoothLEManufacturerData]].GetMethod('Add')
} catch { Say "ERR $_"; exit 1 }

$pub = $null
$said = ''
function Report {
    if ($null -eq $script:pub) { return }
    $st = "$($script:pub.Status)"
    $now = switch ($st) { 'Started' { 'ON' } 'Aborted' { 'ERR Bluetooth is off or can''t advertise' } default { '' } }
    if ($now -ne '' -and $now -ne $script:said) { $script:said = $now; Say $now }
}
function Publish([byte[]]$data) {
    if ($script:pub) { $script:pub.Stop() }
    $p = New-Object Windows.Devices.Bluetooth.Advertisement.BluetoothLEAdvertisementPublisher
    $md = [Windows.Devices.Bluetooth.Advertisement.BluetoothLEManufacturerData]::new()
    $md.CompanyId = 0xFFFF
    $md.Data = [System.Runtime.InteropServices.WindowsRuntime.WindowsRuntimeBufferExtensions]::AsBuffer($data)
    [void]$add.Invoke($p.Advertisement.ManufacturerData, [object[]]@($md.psobject.BaseObject))
    $p.Start()
    $script:pub = $p
    # give the radio a moment, so the report says whether it took
    for ($i = 0; $i -lt 8 -and "$($p.Status)" -eq 'Waiting'; $i++) { Start-Sleep -Milliseconds 50 }
}

Say 'OK'
while ($true) {
    # Console input can't be awaited here, so the app sends "?" now and then to hear how the radio is doing
    $line = [Console]::In.ReadLine()
    if ($null -eq $line -or $line -eq 'Q') { break }
    try {
        if ($line.StartsWith('P ')) {
            $hex = $line.Substring(2).Trim()
            $bytes = [byte[]]::new($hex.Length / 2)
            for ($i = 0; $i -lt $bytes.Length; $i++) { $bytes[$i] = [Convert]::ToByte($hex.Substring($i * 2, 2), 16) }
            Publish $bytes
        } elseif ($line -eq 'S') {
            if ($pub) { $pub.Stop(); $pub = $null }
            $said = 'OFF'; Say 'OFF'
        }
    } catch { Say "ERR $_" }
    Report
}
if ($pub) { $pub.Stop() }
