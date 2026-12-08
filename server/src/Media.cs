using System;
using System.Threading;
using Windows.Foundation;
using Windows.Media.Control;
using Windows.Storage.Streams;

namespace SYNCO
{
    // Lo que se está reproduciendo en la PC (Spotify, YouTube en el navegador, VLC, Películas y TV…),
    // usando los controles multimedia del sistema de Windows: título, artista, tapa, tiempo y control real.
    static class Media
    {
        static GlobalSystemMediaTransportControlsSessionManager mgr;

        static T Wait<T>(IAsyncOperation<T> op)
        {
            for (int i = 0; i < 400 && op.Status == AsyncStatus.Started; i++) Thread.Sleep(5);
            return op.Status == AsyncStatus.Completed ? op.GetResults() : default(T);
        }

        static GlobalSystemMediaTransportControlsSession Session()
        {
            if (mgr == null) mgr = Wait(GlobalSystemMediaTransportControlsSessionManager.RequestAsync());
            return mgr == null ? null : mgr.GetCurrentSession();
        }

        static string AppName(string id)
        {
            if (string.IsNullOrEmpty(id)) return "";
            var n = id;
            int bang = n.IndexOf('!'); if (bang > 0) n = n.Substring(bang + 1);
            if (n.EndsWith(".exe", StringComparison.OrdinalIgnoreCase)) n = n.Substring(0, n.Length - 4);
            int us = n.IndexOf('_'); if (us > 0 && n.Contains(".")) n = n.Substring(0, us);
            int dot = n.LastIndexOf('.'); if (dot >= 0 && dot < n.Length - 1) n = n.Substring(dot + 1);
            if (n.Length > 0) n = char.ToUpper(n[0]) + n.Substring(1);
            return n;
        }

        // Estado actual. img = true agrega la tapa (el celular la pide solo cuando cambia la canción o el video).
        public static object NowPlaying(bool img)
        {
            try
            {
                var s = Session();
                if (s == null) return new { t = "np", has = false };
                var p = Wait(s.TryGetMediaPropertiesAsync());
                var tl = s.GetTimelineProperties();
                var pb = s.GetPlaybackInfo();
                bool playing = pb.PlaybackStatus == GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing;
                double pos = tl.Position.TotalSeconds;
                if (playing) pos += (DateTimeOffset.Now - tl.LastUpdatedTime).TotalSeconds;
                double dur = (tl.EndTime - tl.StartTime).TotalSeconds;
                if (dur > 0) pos = Math.Max(0, Math.Min(dur, pos));
                string title = p != null ? (p.Title ?? "") : "", artist = p != null ? (p.Artist ?? "") : "";
                string pic = img && p != null && p.Thumbnail != null ? Thumb(p.Thumbnail) : null;
                var c = pb.Controls;
                return new
                {
                    t = "np", has = true, app = AppName(s.SourceAppUserModelId), title = title, artist = artist,
                    album = p != null ? (p.AlbumTitle ?? "") : "", playing = playing, pos = pos, dur = dur,
                    seek = c.IsPlaybackPositionEnabled, key = s.SourceAppUserModelId + "|" + title + "|" + artist, img = pic
                };
            }
            catch (Exception e) { mgr = null; return new { t = "np", has = false, err = e.Message }; }
        }

        // Tapa del disco o miniatura del video, achicada a JPEG.
        static string Thumb(IRandomAccessStreamReference r)
        {
            try
            {
                using (var st = Wait(r.OpenReadAsync()))
                {
                    if (st == null || st.Size == 0 || st.Size > 8 * 1024 * 1024) return null;
                    var dr = new DataReader(st.GetInputStreamAt(0));
                    uint n = Wait(dr.LoadAsync((uint)st.Size));
                    var bytes = new byte[n]; dr.ReadBytes(bytes);
                    using (var ms = new System.IO.MemoryStream(bytes))
                    using (var bmp = new System.Drawing.Bitmap(ms))
                    {
                        int w = Math.Min(480, bmp.Width), h = Math.Max(1, bmp.Height * w / Math.Max(1, bmp.Width));
                        using (var small = new System.Drawing.Bitmap(bmp, w, h))
                        using (var outp = new System.IO.MemoryStream())
                        {
                            small.Save(outp, System.Drawing.Imaging.ImageFormat.Jpeg);
                            return Convert.ToBase64String(outp.ToArray());
                        }
                    }
                }
            }
            catch { return null; }
        }

        // Control real del reproductor: play, pausa, siguiente, anterior, detener, adelantar y retroceder.
        public static object Control(string op, double secs)
        {
            GlobalSystemMediaTransportControlsSession s = null;
            try { s = Session(); } catch { mgr = null; }
            if (s == null)
            {
                // Sin reproductor que lo informe: teclas multimedia y flechas.
                switch (op)
                {
                    case "toggle": case "play": case "pause": Input.Tap("MEDIA_PLAY_PAUSE"); break;
                    case "next": Input.Tap("MEDIA_NEXT"); break;
                    case "prev": Input.Tap("MEDIA_PREV"); break;
                    case "stop": Input.Tap("MEDIA_STOP"); break;
                    case "skip": Input.Tap(secs > 0 ? "RIGHT" : "LEFT"); break;
                }
                return NowPlaying(false);
            }
            switch (op)
            {
                case "toggle": Wait(s.TryTogglePlayPauseAsync()); break;
                case "play": Wait(s.TryPlayAsync()); break;
                case "pause": Wait(s.TryPauseAsync()); break;
                case "next": Wait(s.TrySkipNextAsync()); break;
                case "prev": Wait(s.TrySkipPreviousAsync()); break;
                case "stop": if (!Wait(s.TryStopAsync())) Wait(s.TryPauseAsync()); break;
                case "seek": case "skip":
                    {
                        var tl = s.GetTimelineProperties();
                        double target = secs;
                        if (op == "skip")
                        {
                            bool playing = s.GetPlaybackInfo().PlaybackStatus == GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing;
                            target = tl.Position.TotalSeconds + (playing ? (DateTimeOffset.Now - tl.LastUpdatedTime).TotalSeconds : 0) + secs;
                        }
                        double end = (tl.EndTime - tl.StartTime).TotalSeconds;
                        if (end > 1) target = Math.Min(end - 1, target);
                        target = Math.Max(0, target);
                        bool ok = s.GetPlaybackInfo().Controls.IsPlaybackPositionEnabled
                                  && Wait(s.TryChangePlaybackPositionAsync((long)(target * 10000000)));
                        // Si el reproductor no acepta saltos: flechas (YouTube, VLC y la mayoría).
                        if (!ok && op == "skip") Input.Tap(secs > 0 ? "RIGHT" : "LEFT");
                        Thread.Sleep(150);
                        break;
                    }
            }
            return NowPlaying(false);
        }
    }
}
