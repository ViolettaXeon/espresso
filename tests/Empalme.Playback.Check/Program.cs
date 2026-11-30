using System.Runtime.InteropServices;
using System.Net;
using Empalme.Audio;
using Empalme.Windows;
using NAudio.Wave;

// WaveOut reads into a byte[] even when the audio format contains floats.
IWaveProvider preview = new PreviewSource([.25f, -.5f, .75f, -1f]);
var format = preview.WaveFormat;
if (format.SampleRate != Track.SampleRate || format.Channels != 2 ||
    format.Encoding != WaveFormatEncoding.IeeeFloat || format.BitsPerSample != 32)
{
    throw new InvalidOperationException("Formato incorrecto para el audio de la vista previa.");
}

var buffer = new byte[format.BlockAlign * 3];
var block = format.BlockAlign;
CheckRead(block, block, .25f, -.5f);
CheckRead(0, block * 3, .75f, -1f);
if (preview.Read(buffer, 0, buffer.Length) != 0)
    throw new InvalidOperationException("El proveedor debe señalar el final de la vista previa.");

Console.WriteLine("La salida de la vista previa conserva las muestras y señala el fin del audio.");

var filtered = new Transition { Volume = VolumeMode.Overlap, Filter = FilterMode.LowIn, Eq = EqMode.BassCenter };
foreach (var x in new[] { 0.0, .25, .5, .75, 1.0 })
{
    if (Automation.Volume(filtered, false, x) != 1 || Automation.Volume(filtered, true, x) != 1)
        throw new InvalidOperationException("Superposición debe mantener ambas ganancias constantes.");
    foreach (var mode in Enum.GetValues<VolumeMode>())
    {
        var active = filtered with { Volume = mode };
        var inactive = active with { Filter = FilterMode.None };
        if (Automation.Volume(active, true, x) != Automation.Volume(inactive, true, x) ||
            Automation.Volume(active, false, x) != Automation.Volume(inactive, false, x))
            throw new InvalidOperationException("Filtrar debe conservar las curvas de volumen.");
    }
}
if (Automation.Filter(filtered, true, 0) != 1 || Automation.Filter(filtered, true, .5) != 0 ||
    Automation.Bass(filtered, true, .25) != 0 || Automation.Bass(filtered, true, .75) != 1)
    throw new InvalidOperationException("El filtro y el intercambio de graves deben conservar sus propias curvas.");

var smooth = filtered with { Volume = VolumeMode.Smooth, Eq = EqMode.BassStart };
if (Automation.Volume(smooth, true, .25) >= .2 || Automation.Volume(smooth, true, .5) is < .499 or > .501 ||
    Automation.Volume(smooth, true, .75) <= .8 ||
    Math.Abs(Automation.Volume(smooth, true, .25) + Automation.Volume(smooth, false, .25) - 1) > 1e-9 ||
    Automation.Bass(smooth, true, 0) != 1 || Automation.Bass(smooth, false, 0) != 0)
    throw new InvalidOperationException("El fundido debe seguir una curva en S y el cambio inicial de graves debe ser inmediato.");

var fast = new Track("208 BPM", new float[Track.SampleRate * 12], 208, 0, []);
var incoming = new Track("113 BPM", MakeSignal(660, seconds: 6), 113, 0, []);
var matched = new Transition { Bars = 2, Volume = VolumeMode.Overlap, Eq = EqMode.None, Filter = FilterMode.None };
if (Math.Abs(matched.Rate(fast, incoming) - 104.0 / 113) > 1e-9 ||
    Math.Abs(matched.Duration(fast, incoming) - 8 * 60.0 / 104) > 1e-9 ||
    Math.Abs(Transition.SnapToGrid(fast.Timing, .6, 2) - 60.0 / 104) > 1e-9)
    throw new InvalidOperationException("La cuadrícula de 208 BPM debe usar el pulso de 104 al mezclar.");

var stretchedPreview = MixRenderer.Render(fast, incoming, matched);
CheckPitch(stretchedPreview, 660);

var mixedPlaylist = PlaylistMix.Render(2, i => i == 0 ? fast : incoming, [matched]).ToArray();
var previewOverlapSamples = (int)Math.Round(stretchedPreview.Overlap * Track.SampleRate) * 2;
if (mixedPlaylist.Length != 2 || mixedPlaylist[0].Count != previewOverlapSamples ||
    !mixedPlaylist[0].Samples.AsSpan(440, previewOverlapSamples - 440)
        .SequenceEqual(stretchedPreview.Samples.AsSpan(440, previewOverlapSamples - 440)))
    throw new InvalidOperationException("La lista y la vista previa deben reutilizar la misma transición sincronizada.");

Console.WriteLine("Curvas independientes, cuadrícula a medio tiempo y sincronización con tono conservado verificadas.");

var roar = new Track("125 BPM", MakeSignal(700, seconds: 7), 125, 0, []);
var scheisse = new Track("131 BPM", new float[Track.SampleRate * 14], 131, 0, []);
var fiveSeconds = (matched with { OverlapLimit = 1 }).WithPreset(Preset.ShortSplitFilter) with { TargetBpm = 130 };
if (!fiveSeconds.IsValid || fiveSeconds.Duration(roar, scheisse) != 5 ||
    Math.Abs(fiveSeconds.RateA(roar) - 130.0 / 125) > 1e-9 ||
    Math.Abs(fiveSeconds.Rate(roar, scheisse) - 130.0 / 131) > 1e-9 ||
    Math.Abs(fiveSeconds.Beat(roar) - 60.0 / 130) > 1e-9 ||
    (fiveSeconds with { Sync = false }).RateA(roar) != 1 ||
    (fiveSeconds with { MixSeconds = double.NaN }).IsValid)
    throw new InvalidOperationException("La duración en segundos y el BPM objetivo deben controlar las dos pistas.");

var warpedA = fiveSeconds with { Volume = VolumeMode.Overlap, Eq = EqMode.None, Filter = FilterMode.None };
CheckPitch(MixRenderer.Render(roar, scheisse, warpedA), 700);
var targetMix = PlaylistMix.Render(2, i => i == 0 ? roar : scheisse, [warpedA]).ToArray();
var usedB = (int)Math.Round(5 * (130.0 / 131) * Track.SampleRate);
if (targetMix.Length != 2 || targetMix[0].Count != 5 * Track.SampleRate * 2 || targetMix[1].Offset != usedB * 2)
    throw new InvalidOperationException("La playlist debe continuar B desde el punto que alcanzó al BPM objetivo.");

var loopEcho = matched.WithPreset(Preset.LoopEcho);
var loopReverb = matched.WithPreset(Preset.LoopReverb);
if (loopEcho is not { Bars: 4, LoopBeats: 4, Effect: EffectMode.EchoHalfEnd } ||
    loopReverb is not { Bars: 2, LoopBeats: 1, Effect: EffectMode.ReverbEnd } ||
    Automation.BassSwitch(EqMode.BassCenter) != .5 ||
    Automation.EffectSend(loopEcho.Effect, 4, 8) != 0 ||
    Automation.EffectSend(loopEcho.Effect, 6, 8) != .5)
    throw new InvalidOperationException("Los perfiles deben conservar bucles y puntos de automatización.");

Console.WriteLine("Duración de cinco segundos, BPM objetivo y perfiles de transición verificados.");

var pulse = Track.SampleRate / 20;
var source = new Track("Pulso", new float[Track.SampleRate * 10], 120, 0, []);
var silence = source with { Stereo = new float[source.Stereo.Length] };
source.Stereo[pulse * 2] = .5f;
var oneBeat = MixRenderer.Render(source, silence, matched with { LoopBeats = 1 });
var fourBeats = MixRenderer.Render(source, silence, matched with { LoopBeats = 4 });
if (oneBeat.Samples[(Track.SampleRate / 2 + pulse) * 2] < .2f ||
    fourBeats.Samples[(Track.SampleRate / 2 + pulse) * 2] != 0 ||
    fourBeats.Samples[(Track.SampleRate * 2 + pulse) * 2] < .2f)
    throw new InvalidOperationException("Los bucles deben repetirse tras uno y cuatro pulsos respectivamente.");

var lastPulse = Track.SampleRate * 4 - pulse;
source.Stereo[lastPulse * 2] = .5f;
var echo = MixRenderer.Render(source, silence, matched with { Effect = EffectMode.EchoHalfEnd });
var reverb = MixRenderer.Render(source, silence, matched with { Effect = EffectMode.ReverbEnd });
if (echo.Samples[(lastPulse + Track.SampleRate / 4) * 2] < .1f ||
    !reverb.Samples.Skip(Track.SampleRate * 8).Any(sample => Math.Abs(sample) > .003f))
    throw new InvalidOperationException("El eco debe llegar tras medio pulso y la reverberación debe continuar tras la mezcla.");

Console.WriteLine("Bucles de uno y cuatro pulsos, eco de medio pulso y cola de reverberación verificados.");

var trackA = new Track("A", MakeSignal(440), 100, 0, []);
var trackB = new Track("B", MakeSignal(660), 125, 0, []);
var mix = MixRenderer.Render(trackA, trackB, new Transition { Preset = Preset.Fade });
var mixProvider = new PreviewSource(mix.Samples);
var chunk = new byte[4096];
var consumed = 0;
int bytes;
while ((bytes = mixProvider.Read(chunk, 0, chunk.Length)) > 0)
    consumed += bytes;
if (consumed != mix.Samples.Length * sizeof(float) || consumed == 0)
    throw new InvalidOperationException("La vista previa renderizada no se leyó por completo.");

var trackC = new Track("C", MakeSignal(880), 124, 0, []);
var autoAB = PlaylistMix.Suggest(trackA.Timing, trackB.Timing);
var autoBC = PlaylistMix.Suggest(trackB.Timing, trackC.Timing);
if (!autoAB.IsValid || autoAB.Sync || !autoBC.Sync ||
    autoAB.Duration(trackA, trackB) > trackB.Seconds / 4 + 1e-8)
    throw new InvalidOperationException("La propuesta automática debe respetar la longitud y el BPM.");
var autoClose = PlaylistMix.Suggest(new TrackTiming(208, 103, 0), new TrackTiming(252, 103.2, 0));
if (autoClose is not { Bars: 8, Sync: true, Volume: VolumeMode.Overlap, Eq: EqMode.BassCenter, Filter: FilterMode.LowIn })
    throw new InvalidOperationException("La propuesta automática para pistas largas de tempo cercano debe usar la superposición.");

var tracks = new[] { trackA, trackB, trackC };
var clips = PlaylistMix.Render(tracks.Length, i => tracks[i], [autoAB, autoBC]).ToArray();
var plannedPairs = 0;
var lazyClips = PlaylistMix.Render(tracks.Length, i => tracks[i], (i, from, to) =>
{
    if (from != tracks[i] || to != tracks[i + 1])
        throw new InvalidOperationException("La mezcla automática debe usar las pistas resueltas.");
    plannedPairs++;
    return PlaylistMix.Suggest(from.Timing, to.Timing);
}).ToArray();
if (plannedPairs != 2 || lazyClips.Length != clips.Length ||
    lazyClips.Zip(clips).Any(pair => pair.First.Count != pair.Second.Count || pair.First.Offset != pair.Second.Offset))
    throw new InvalidOperationException("La cola resuelta de forma diferida debe conservar las transiciones.");
if (clips.Count(clip => clip.Gain == 1) != 2 ||
    !clips.Any(clip => ReferenceEquals(clip.Samples, trackC.Stereo)) ||
    clips.Any(clip => clip.Count <= 0 || clip.Offset + clip.Count > clip.Samples.Length))
    throw new InvalidOperationException("La reproducción debe incluir los dos mixes y el final de C.");
var cut = new Transition { Preset = Preset.None, StartA = trackA.Seconds };
var dry = PlaylistMix.Render(2, i => tracks[i], [cut]).ToArray();
if (dry.Length != 2 || dry[0].Count != trackA.Stereo.Length || dry[1].Count != trackB.Stereo.Length)
    throw new InvalidOperationException("El corte directo debe conservar ambas secciones sin duplicarlas.");

Console.WriteLine("Playlist con dos transiciones y corte directo verificados.");

if (OperatingSystem.IsWindows() && WinMm.GetDeviceCount() > 0)
{
    using var output = new WaveOutEvent();
    var completed = new TaskCompletionSource<Exception?>(TaskCreationOptions.RunContinuationsAsynchronously);
    output.PlaybackStopped += (_, args) => completed.TrySetResult(args.Exception);
    output.Init(new PreviewSource(mix.Samples));
    output.Play();
    if (await completed.Task.WaitAsync(TimeSpan.FromSeconds(10)) is { } error)
        throw new InvalidOperationException("Falló la reproducción de la vista previa en WaveOut.", error);
    Console.WriteLine("WaveOut reprodujo la transición renderizada hasta el final.");
}
else
{
    Console.WriteLine("La transición renderizada pasó la lectura completa. No hay un dispositivo WaveOut para probar la salida física.");
}

using var catalogHttp = new HttpClient(new SonovaultFixture());
var catalog = await new Sonovault(catalogHttp).SearchAsync("test-key", "Artista & grupo", "Tema + remix", CancellationToken.None);
if (catalog.Length != 2 || catalog[0] is not { Bpm: 103, HasBpm: true } || catalog[1].HasBpm)
    throw new InvalidOperationException("La consulta debe aceptar BPM numéricos e indicar los datos ausentes.");

var knownTempo = TrackAnalysis.Analyze(trackA.Path, trackA.Stereo, knownBpm: 103);
if (knownTempo.Bpm != 103 || !double.IsFinite(knownTempo.BeatPhase))
    throw new InvalidOperationException("El BPM del catálogo debe alimentar el análisis local de fase.");

var bassWave = TrackAnalysis.Analyze("Graves", MakeSignal(60)).Waveform!.Peaks(.05, .2);
var midWave = TrackAnalysis.Analyze("Medios", MakeSignal(850)).Waveform!.Peaks(.05, .2);
var trebleWave = TrackAnalysis.Analyze("Agudos", MakeSignal(6000)).Waveform!.Peaks(.05, .2);
if (bassWave.Bass <= bassWave.Mid || midWave.Mid <= Math.Max(midWave.Bass, midWave.Treble) ||
    trebleWave.Treble <= trebleWave.Mid)
    throw new InvalidOperationException("La forma de onda debe distinguir las tres bandas de frecuencia.");

Console.WriteLine("Consulta Sonovault simulada y BPM del catálogo verificados.");

static void CheckPitch(Preview mix, int expected)
{
    var rising = 0;
    for (var frame = Track.SampleRate; frame < 3 * Track.SampleRate; frame++)
        if (mix.Samples[2 * (frame - 1)] <= 0 && mix.Samples[2 * frame] > 0)
            rising++;
    if (Math.Abs(rising / 2.0 - expected) > 2)
        throw new InvalidOperationException($"La sincronización debe conservar {expected} Hz. Se midieron {rising / 2.0} Hz.");
}

static float[] MakeSignal(int frequency, double seconds = .25)
{
    var samples = new float[(int)(seconds * Track.SampleRate) * 2];
    for (var frame = 0; frame < samples.Length / 2; frame++)
    {
        var amplitude = (float)(.1 * Math.Sin(2 * Math.PI * frequency * frame / Track.SampleRate));
        samples[frame * 2] = amplitude;
        samples[frame * 2 + 1] = amplitude;
    }
    return samples;
}

void CheckRead(int offset, int count, float left, float right)
{
    Array.Fill(buffer, (byte)0xCC);
    var read = preview.Read(buffer, offset, count);
    if (read != block || BitConverter.ToSingle(buffer, offset) != left ||
        BitConverter.ToSingle(buffer, offset + sizeof(float)) != right ||
        buffer.Take(offset).Any(value => value != 0xCC) ||
        buffer.Skip(offset + read).Any(value => value != 0xCC))
    {
        throw new InvalidOperationException("El proveedor debe escribir un bloque estéreo en el búfer de WinMM.");
    }
}


internal static class WinMm
{
    [DllImport("winmm.dll", EntryPoint = "waveOutGetNumDevs", ExactSpelling = true)]
    internal static extern uint GetDeviceCount();
}


internal sealed class SonovaultFixture : HttpMessageHandler
{
    protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
    {
        var url = request.RequestUri!.AbsoluteUri;
        if (request.Method != HttpMethod.Get || request.Content is not null ||
            url != "https://api.sonovault.now/v1/tracks/search?limit=10&artist=Artista%20%26%20grupo&title=Tema%20%2B%20remix" ||
            !request.Headers.GetValues("x-api-key").SequenceEqual(new[] { "test-key" }))
            throw new InvalidOperationException("La petición no coincide con el contrato de Sonovault.");

        return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK)
        {
            Content = new StringContent("""
                {"results":[{"title":"Tema","bpm":103,"duration":208,"artists":[{"name":"Artista"}]},
                {"title":"Tema edit","bpm":null,"artists":[]}],"next_cursor":null}
                """, System.Text.Encoding.UTF8, "application/json")
        });
    }
}
