using System.Runtime.InteropServices;
using System.Net;
using Espresso.Audio;
using Espresso.Windows;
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

if (Math.Abs(new TrackTiming(10, 120, -.15).Snap(0) - .35) > .00001)
    throw new InvalidOperationException("El primer pulso válido no debe truncarse al inicio del archivo.");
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
if (Automation.Filter(filtered, true, 0) != .86 || Automation.Filter(filtered, true, .55) != 0 ||
    Automation.Filter(filtered, true, .25) is < .48 or > .50 ||
    Automation.Bass(filtered, true, .25) != 0 || Automation.Bass(filtered, true, .75) != 1)
    throw new InvalidOperationException("El filtro y el intercambio de graves deben conservar sus propias curvas.");

var smooth = filtered with { Volume = VolumeMode.Smooth, Eq = EqMode.BassStart };
if (Math.Abs(Automation.Volume(smooth, true, .5) - Math.Sqrt(.5)) > 1e-9 ||
    Math.Abs(Math.Pow(Automation.Volume(smooth, true, .25), 2) +
             Math.Pow(Automation.Volume(smooth, false, .25), 2) - 1) > 1e-9 ||
    Automation.Bass(smooth, true, 0) != 1 || Automation.Bass(smooth, false, 0) != 0)
    throw new InvalidOperationException("El fundido debe mantener potencia constante y el cambio inicial de graves debe ser inmediato.");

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
    !mixedPlaylist[0].Samples.AsSpan(1764, previewOverlapSamples - 1764)
        .SequenceEqual(stretchedPreview.Samples.AsSpan(1764, previewOverlapSamples - 1764)))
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
var mashup = matched.WithPreset(Preset.Mashup);
if (loopEcho is not { Bars: 4, LoopBeats: 4, Effect: EffectMode.EchoHalfEnd } ||
    loopReverb is not { Bars: 2, LoopBeats: 1, Effect: EffectMode.ReverbEnd } ||
    mashup is not { Bars: 4, Volume: VolumeMode.RampCut, Eq: EqMode.BassCenter, Filter: FilterMode.LowIn } ||
    Automation.Volume(mashup, true, 0) != 0 || Automation.Volume(mashup, true, .5) != .5 ||
    Automation.Volume(mashup, true, 1) != 1 || Automation.Volume(mashup, false, .5) != 1 ||
    Automation.Volume(mashup, false, 1) != 0 ||
    Automation.BassSwitch(EqMode.BassCenter) != .5 ||
    Automation.Mid(filtered, false, .2) <= Automation.Mid(filtered with { Filter = FilterMode.None }, false, .2) ||
    Automation.Bass(filtered with { Eq = EqMode.BassEnd }, true, .99) != 0 ||
    Automation.EffectSend(loopEcho.Effect, 4, 8, .5) != 0 ||
    Automation.EffectSend(loopEcho.Effect, 7.7, 8, .5) != 0 ||
    Automation.EffectSend(loopEcho.Effect, 7.9, 8, .5) != 1 ||
    Automation.EffectSend(loopEcho.Effect, 7.7, 8, .75) != 1 ||
    Automation.EffectSend(EffectMode.ReverbMid, 4.1, 8, .5) != 0)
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

var knownTempo = TrackAnalysis.Analyze(trackA.Path, trackA.Stereo, knownBpm: 103);
if (knownTempo.Bpm != 103 || !double.IsFinite(knownTempo.BeatPhase))
    throw new InvalidOperationException("El BPM conocido debe alimentar el análisis local de fase.");

var bassWave = TrackAnalysis.Analyze("Graves", MakeSignal(60)).Waveform!.Peaks(.05, .2);
var midWave = TrackAnalysis.Analyze("Medios", MakeSignal(850)).Waveform!.Peaks(.05, .2);
var trebleWave = TrackAnalysis.Analyze("Agudos", MakeSignal(6000)).Waveform!.Peaks(.05, .2);
if (bassWave.Bass <= bassWave.Mid || midWave.Mid <= Math.Max(midWave.Bass, midWave.Treble) ||
    trebleWave.Treble <= trebleWave.Mid)
    throw new InvalidOperationException("La forma de onda debe distinguir las tres bandas de frecuencia.");

Console.WriteLine("Análisis de BPM y bandas de frecuencia verificado.");

CheckReferenceMixes();

static void CheckReferenceMixes()
{
    const int hz = Track.SampleRate;
    var bass = new Track("Graves", MakeSignal(50, 20), 120, 0, []);
    var empty = bass with { Stereo = new float[bass.Stereo.Length] };
    var manual = new Transition { Preset = Preset.Custom, Bars = 8, Volume = VolumeMode.Overlap,
        Eq = EqMode.BassCenter, Filter = FilterMode.LowIn };
    var rendered = MixRenderer.Render(bass, empty, manual);
    if (rendered.Samples.Take(2 * hz).Max() < .07f ||
        rendered.Samples.Skip(18 * hz).Take(hz).Max() > .009f)
        throw new InvalidOperationException("El cambio central debe retirar el subgrave de A.");

    var impulses = empty with { Stereo = new float[empty.Stereo.Length] };
    impulses.Stereo[2 * hz] = .7f;
    var suggested = manual.Suggest(bass, impulses);
    if (suggested.StartB != 1)
        throw new InvalidOperationException("La sugerencia debe detectar la entrada tras el silencio.");

    var hit = 4 * hz - 800;
    impulses.Stereo[2 * hit] = .6f;
    var tail = MixRenderer.Render(impulses, empty, manual with { Bars = 2, Volume = VolumeMode.Smooth,
        Eq = EqMode.ThreeBands, Filter = FilterMode.LowInHighOut, Effect = EffectMode.EchoQuarterThreeEnd });
    if (tail.Samples[2 * (hit + (int)Math.Round(.375 * hz))] < .12f)
        throw new InvalidOperationException("El eco de ¾ debe conservar la voz al cerrar las bandas.");

    var loop = impulses with { Bpm = 127, Stereo = new float[impulses.Stereo.Length] };
    loop.Stereo[0] = .8f;
    var repeat = MixRenderer.Render(loop, empty, new Transition
        { LoopBeats = 1, Sync = false, MixSeconds = 6, Eq = EqMode.None, Filter = FilterMode.None });
    for (var beat = 1; beat <= 12; beat++)
        if (repeat.Samples[2 * (int)Math.Round(beat * 60.0 * hz / 127)] < .55f)
            throw new InvalidOperationException("El bucle debe conservar el ataque sin acumular desfase.");

    var cutMix = MixRenderer.Render(bass, empty, new Transition
        { MixSeconds = 1.005, Eq = EqMode.None, Filter = FilterMode.None });
    var end = (int)Math.Round(cutMix.Overlap * hz) * 2;
    if (Math.Abs(cutMix.Samples[end - 2]) > .0001 || cutMix.Samples[end] != 0)
        throw new InvalidOperationException("El corte no debe dejar pasar audio de A.");
    foreach (var frequency in new[] { 50, 1000, 6500 })
    {
        var left = MakeSignal(frequency, 5);
        var right = MakeSignal(frequency, 5);
        for (var i = 0; i < left.Length; i += 2)
            left[i + 1] = right[i] = 0;
        var powerMix = MixRenderer.Render(empty with { Stereo = left }, empty with { Stereo = right },
            manual with { Bars = 2, Volume = VolumeMode.Smooth, Eq = EqMode.ThreeBands, Filter = FilterMode.None });
        double EnergyAt(double time) => powerMix.Samples.Skip((int)Math.Round(time * hz) * 2)
            .Take(hz * 16 / 100).Sum(v => (double)v * v);
        if (Math.Abs(10 * Math.Log10(EnergyAt(1.96) / EnergyAt(.15))) > .5)
            throw new InvalidOperationException($"Pérdida de potencia a {frequency} Hz.");
    }
    var echoSettings = manual with { Bars = 2, Eq = EqMode.None, Filter = FilterMode.None,
        Effect = EffectMode.EchoHalfEnd, EffectLevel = 40, EchoFeedback = 25, EchoRepeats = 2 };
    var taps = MixRenderer.Render(impulses, empty, echoSettings).Samples;
    if (Math.Abs(taps[(hit + hz / 4) * 2] - .24) > .01 ||
        Math.Abs(taps[(hit + hz / 2) * 2 + 1] - .06) > .01 || taps[(hit + hz * 3 / 4) * 2] != 0)
        throw new InvalidOperationException("El eco debe respetar la intensidad, la realimentación y la duración.");
    Console.WriteLine("Potencia, graves, ataques, eco, bucles y cortes verificados.");
}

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
