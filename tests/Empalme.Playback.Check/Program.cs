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

var tracks = new[] { trackA, trackB, trackC };
var clips = PlaylistMix.Render(tracks.Length, i => tracks[i], [autoAB, autoBC]).ToArray();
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

Console.WriteLine("Consulta Sonovault simulada y BPM del catálogo verificados.");

static float[] MakeSignal(int frequency)
{
    var samples = new float[Track.SampleRate * 2 / 4];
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
