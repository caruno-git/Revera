/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

// WinRT invokes ButtonPressed on MTA threadpool threads where PowerShell scriptblocks lack a runspace,
// and delivers WinRT COM RCWs where args.GetType() is System.__ComObject. Passing the WinRT interface
// Type objects to ReveraSmtcSink ensures Button/Seek properties resolve reliably, while local artwork
// bytes load via InMemoryRandomAccessStream + CreateFromStream so unpackaged desktop apps display covers.
internal val WINDOWS_SMTC_POWERSHELL_SCRIPT = """
    ${'$'}ErrorActionPreference = 'Stop'
    ${'$'}ProgressPreference = 'SilentlyContinue'
    [Console]::InputEncoding = [System.Text.Encoding]::UTF8
    [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
    try {
        Add-Type -AssemblyName System.Runtime.WindowsRuntime
        [void][Windows.Media.Playback.MediaPlayer, Windows.Media.Playback, ContentType=WindowsRuntime]
        [void][Windows.Media.SystemMediaTransportControls, Windows.Media, ContentType=WindowsRuntime]
        [void][Windows.Media.SystemMediaTransportControlsButtonPressedEventArgs, Windows.Media, ContentType=WindowsRuntime]
        [void][Windows.Media.PlaybackPositionChangeRequestedEventArgs, Windows.Media, ContentType=WindowsRuntime]
        [void][Windows.Media.MediaPlaybackType, Windows.Media, ContentType=WindowsRuntime]
        [void][Windows.Media.MediaPlaybackStatus, Windows.Media, ContentType=WindowsRuntime]
        [void][Windows.Media.SystemMediaTransportControlsTimelineProperties, Windows.Media, ContentType=WindowsRuntime]
        [void][Windows.Storage.Streams.InMemoryRandomAccessStream, Windows.Storage.Streams, ContentType=WindowsRuntime]
        [void][Windows.Storage.Streams.DataWriter, Windows.Storage.Streams, ContentType=WindowsRuntime]
        [void][Windows.Storage.Streams.RandomAccessStreamReference, Windows.Storage.Streams, ContentType=WindowsRuntime]
        [void][Windows.Foundation.TypedEventHandler`2, Windows.Foundation, ContentType=WindowsRuntime]
        ${'$'}cs = @"
    using System;
    using System.Diagnostics;
    using System.Reflection;
    using System.Runtime.InteropServices;
    public sealed class ReveraSmtcSink {
        private static readonly object OutLock = new object();
        private readonly PropertyInfo _buttonProp;
        private readonly PropertyInfo _seekProp;
        public ReveraSmtcSink(Type buttonArgsType, Type seekArgsType) {
            _buttonProp = buttonArgsType != null ? buttonArgsType.GetProperty("Button") : null;
            _seekProp = seekArgsType != null ? seekArgsType.GetProperty("RequestedPlaybackPosition") : null;
        }
        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool SetProcessWorkingSetSize(IntPtr proc, IntPtr min, IntPtr max);
        public static void TrimMemory() {
            try {
                GC.Collect();
                GC.WaitForPendingFinalizers();
                GC.Collect();
                using (var proc = Process.GetCurrentProcess()) {
                    SetProcessWorkingSetSize(proc.Handle, (IntPtr)(-1), (IntPtr)(-1));
                }
            } catch { }
        }
        public static void Emit(string jsonLine) {
            lock (OutLock) {
                Console.Out.WriteLine(jsonLine);
                Console.Out.Flush();
            }
        }
        public void OnButton(object sender, object args) {
            if (args == null) return;
            try {
                var prop = _buttonProp ?? args.GetType().GetProperty("Button");
                if (prop == null) return;
                var val = prop.GetValue(args, null);
                if (val == null) return;
                string raw = val.ToString();
                string cmd = null;
                if (raw == "Play" || raw == "0") cmd = "PLAY";
                else if (raw == "Pause" || raw == "1") cmd = "PAUSE";
                else if (raw == "Stop" || raw == "2") cmd = "STOP";
                else if (raw == "Next" || raw == "6") cmd = "NEXT";
                else if (raw == "Previous" || raw == "7") cmd = "PREVIOUS";
                if (cmd != null) Emit("{\"type\":\"command\",\"command\":\"" + cmd + "\"}");
            } catch { }
        }
        public void OnSeek(object sender, object args) {
            if (args == null) return;
            try {
                var prop = _seekProp ?? args.GetType().GetProperty("RequestedPlaybackPosition");
                if (prop == null) return;
                var val = prop.GetValue(args, null);
                if (val is TimeSpan) {
                    long ms = (long)((TimeSpan)val).TotalMilliseconds;
                    if (ms < 0) ms = 0;
                    Emit("{\"type\":\"seek\",\"positionMs\":" + ms + "}");
                }
            } catch { }
        }
    }
    "@
        Add-Type -TypeDefinition ${'$'}cs
        try { [ReveraSmtcSink]::TrimMemory() } catch { ${'$'}null = ${'$'}_ }
        ${'$'}asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { ${'$'}_.Name -eq 'AsTask' -and ${'$'}_.GetParameters().Count -eq 1 -and ${'$'}_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
        ${'$'}asTaskUInt32 = ${'$'}asTaskGeneric.MakeGenericMethod([UInt32])
        ${'$'}asTaskBool = ${'$'}asTaskGeneric.MakeGenericMethod([Boolean])
        ${'$'}buttonArgsType = [Windows.Media.SystemMediaTransportControlsButtonPressedEventArgs]
        ${'$'}seekArgsType = [Windows.Media.PlaybackPositionChangeRequestedEventArgs]
        ${'$'}sink = New-Object ReveraSmtcSink(${'$'}buttonArgsType, ${'$'}seekArgsType)
        ${'$'}player = [Windows.Media.Playback.MediaPlayer]::new()
        ${'$'}player.CommandManager.IsEnabled = ${'$'}false
        ${'$'}smtc = ${'$'}player.SystemMediaTransportControls
        ${'$'}smtc.IsEnabled = ${'$'}true
        ${'$'}smtc.IsPlayEnabled = ${'$'}true
        ${'$'}smtc.IsPauseEnabled = ${'$'}true
        ${'$'}smtc.IsStopEnabled = ${'$'}true
        ${'$'}smtc.IsNextEnabled = ${'$'}true
        ${'$'}smtc.IsPreviousEnabled = ${'$'}true
        ${'$'}btnType = [Windows.Foundation.TypedEventHandler[Windows.Media.SystemMediaTransportControls, Windows.Media.SystemMediaTransportControlsButtonPressedEventArgs]]
        ${'$'}seekType = [Windows.Foundation.TypedEventHandler[Windows.Media.SystemMediaTransportControls, Windows.Media.PlaybackPositionChangeRequestedEventArgs]]
        ${'$'}btnToken = ${'$'}smtc.add_ButtonPressed([System.Delegate]::CreateDelegate(${'$'}btnType, ${'$'}sink, ${'$'}sink.GetType().GetMethod("OnButton")))
        ${'$'}seekToken = ${'$'}smtc.add_PlaybackPositionChangeRequested([System.Delegate]::CreateDelegate(${'$'}seekType, ${'$'}sink, ${'$'}sink.GetType().GetMethod("OnSeek")))
        try { [ReveraSmtcSink]::TrimMemory() } catch { ${'$'}null = ${'$'}_ }
        [ReveraSmtcSink]::Emit('{"type":"ready","available":true}')
        ${'$'}lastMetaKey = ${'$'}null
        ${'$'}lastCoverUrl = ''
        ${'$'}currentThumbStream = ${'$'}null
        ${'$'}sep = [char]31
        while ((${'$'}line = [Console]::In.ReadLine()) -ne ${'$'}null) {
            if ([string]::IsNullOrWhiteSpace(${'$'}line)) { continue }
            try {
                ${'$'}msg = ${'$'}line | ConvertFrom-Json
                ${'$'}smtc.IsNextEnabled = [bool]${'$'}msg.canNext
                ${'$'}smtc.IsPreviousEnabled = [bool]${'$'}msg.canPrevious
                if ([bool]${'$'}msg.isPlaying) {
                    ${'$'}smtc.PlaybackStatus = [Windows.Media.MediaPlaybackStatus]::Playing
                } elseif ([string]::IsNullOrEmpty([string]${'$'}msg.title) -and [string]::IsNullOrEmpty([string]${'$'}msg.trackId)) {
                    ${'$'}smtc.PlaybackStatus = [Windows.Media.MediaPlaybackStatus]::Stopped
                } else {
                    ${'$'}smtc.PlaybackStatus = [Windows.Media.MediaPlaybackStatus]::Paused
                }
                ${'$'}titleStr = [string]${'$'}msg.title
                ${'$'}artistStr = [string]${'$'}msg.artist
                ${'$'}albumStr = [string]${'$'}msg.album
                ${'$'}coverImgPath = if (${'$'}msg.coverImagePath) { [string]${'$'}msg.coverImagePath } else { '' }
                ${'$'}coverStr = if (${'$'}coverImgPath.Length -gt 0) { 'file:' + ${'$'}coverImgPath } elseif (${'$'}msg.coverUrl -and (${'$'}msg.coverUrl -match '^https?://')) { [string]${'$'}msg.coverUrl } else { '' }
                ${'$'}metaKey = ${'$'}titleStr + ${'$'}sep + ${'$'}artistStr + ${'$'}sep + ${'$'}albumStr + ${'$'}sep + ${'$'}coverStr
                if (${'$'}metaKey -ne ${'$'}lastMetaKey) {
                    ${'$'}updater = ${'$'}smtc.DisplayUpdater
                    ${'$'}updater.Type = [Windows.Media.MediaPlaybackType]::Music
                    ${'$'}updater.MusicProperties.Title = ${'$'}titleStr
                    ${'$'}updater.MusicProperties.Artist = ${'$'}artistStr
                    ${'$'}updater.MusicProperties.AlbumTitle = ${'$'}albumStr
                    if (${'$'}coverStr -ne ${'$'}lastCoverUrl) {
                        ${'$'}prevStream = ${'$'}currentThumbStream
                        ${'$'}currentThumbStream = ${'$'}null
                        if (${'$'}coverImgPath.Length -gt 0 -and [System.IO.File]::Exists(${'$'}coverImgPath)) {
                            try {
                                ${'$'}imgBytes = [System.IO.File]::ReadAllBytes(${'$'}coverImgPath)
                                if (${'$'}imgBytes.Length -gt 0) {
                                    ${'$'}mem = [Windows.Storage.Streams.InMemoryRandomAccessStream]::new()
                                    ${'$'}dw = [Windows.Storage.Streams.DataWriter]::new(${'$'}mem)
                                    ${'$'}dw.WriteBytes(${'$'}imgBytes)
                                    ${'$'}tStore = ${'$'}asTaskUInt32.Invoke(${'$'}null, @(${'$'}dw.StoreAsync()))
                                    ${'$'}null = ${'$'}tStore.Wait(3000)
                                    ${'$'}tFlush = ${'$'}asTaskBool.Invoke(${'$'}null, @(${'$'}dw.FlushAsync()))
                                    ${'$'}null = ${'$'}tFlush.Wait(3000)
                                    ${'$'}null = ${'$'}dw.DetachStream()
                                    ${'$'}dw.Dispose()
                                    ${'$'}mem.Seek(0)
                                    ${'$'}updater.Thumbnail = [Windows.Storage.Streams.RandomAccessStreamReference]::CreateFromStream(${'$'}mem)
                                    ${'$'}currentThumbStream = ${'$'}mem
                                } else {
                                    ${'$'}updater.Thumbnail = ${'$'}null
                                }
                            } catch { ${'$'}updater.Thumbnail = ${'$'}null }
                        } elseif (${'$'}coverStr.Length -gt 0 -and ${'$'}coverStr -match '^https?://') {
                            try {
                                ${'$'}updater.Thumbnail = [Windows.Storage.Streams.RandomAccessStreamReference]::CreateFromUri([System.Uri]::new(${'$'}coverStr))
                            } catch { ${'$'}updater.Thumbnail = ${'$'}null }
                        } else {
                            ${'$'}updater.Thumbnail = ${'$'}null
                        }
                        ${'$'}lastCoverUrl = ${'$'}coverStr
                        ${'$'}updater.Update()
                        if (${'$'}prevStream -ne ${'$'}null) { try { ${'$'}prevStream.Dispose() } catch { ${'$'}null = ${'$'}_ } }
                    } else {
                        ${'$'}updater.Update()
                    }
                    ${'$'}lastMetaKey = ${'$'}metaKey
                }
                if ([long]${'$'}msg.durationMs -gt 0) {
                    ${'$'}tl = [Windows.Media.SystemMediaTransportControlsTimelineProperties]::new()
                    ${'$'}tl.StartTime = [TimeSpan]::Zero
                    ${'$'}tl.MinSeekTime = [TimeSpan]::Zero
                    ${'$'}tl.EndTime = [TimeSpan]::FromMilliseconds([double]${'$'}msg.durationMs)
                    ${'$'}tl.MaxSeekTime = ${'$'}tl.EndTime
                    ${'$'}pos = [Math]::Max(0.0, [Math]::Min([double]${'$'}msg.positionMs, [double]${'$'}msg.durationMs))
                    ${'$'}tl.Position = [TimeSpan]::FromMilliseconds(${'$'}pos)
                    ${'$'}smtc.UpdateTimelineProperties(${'$'}tl)
                }
            } catch { ${'$'}null = ${'$'}_ }
        }
        if (${'$'}currentThumbStream -ne ${'$'}null) { try { ${'$'}currentThumbStream.Dispose() } catch { ${'$'}null = ${'$'}_ } }
        ${'$'}smtc.remove_ButtonPressed(${'$'}btnToken)
        ${'$'}smtc.remove_PlaybackPositionChangeRequested(${'$'}seekToken)
        ${'$'}smtc.IsEnabled = ${'$'}false
        ${'$'}player.Dispose()
    } catch {
        ${'$'}reason = (${'$'}_.Exception.Message -replace '[\\"]', '')
        [Console]::Out.WriteLine('{"type":"ready","available":false,"reason":"' + ${'$'}reason + '"}')
        [Console]::Out.Flush()
    }
""".trimIndent()
