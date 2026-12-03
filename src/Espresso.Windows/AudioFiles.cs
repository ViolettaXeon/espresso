using Espresso.Audio;
using NAudio.Wave;
using NAudio.Wave.SampleProviders;

namespace Espresso.Windows;

internal static class AudioFiles
{
    public static Track Load(string path, TrackTiming? timing = null, double? knownBpm = null)
    {
        using var reader = new MediaFoundationReader(path);
        ISampleProvider source = reader.ToSampleProvider();
        if (source.WaveFormat.Channels == 1)
            source = new MonoToStereoSampleProvider(source);
        if (source.WaveFormat.Channels != 2)
            throw new InvalidDataException("Selecciona un archivo mono o estéreo.");
        if (source.WaveFormat.SampleRate != Track.SampleRate)
            source = new WdlResamplingSampleProvider(source, Track.SampleRate);

        var samples = new List<float>();
        var buffer = new float[Track.SampleRate * 2];
        int read;
        while ((read = source.Read(buffer, 0, buffer.Length)) > 0)
            samples.AddRange(buffer.AsSpan(0, read));

        var stereo = samples.ToArray();
        return timing is { } known ? new Track(path, stereo, known.Bpm, known.BeatPhase, [])
            : TrackAnalysis.Analyze(path, stereo, knownBpm);
    }
}
