using Empalme.Audio;
using NAudio.Wave;
using NAudio.Wave.SampleProviders;

namespace Empalme.Windows;

internal static class AudioFiles
{
    public static Track Load(string path)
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

        return TrackAnalysis.Analyze(path, samples.ToArray());
    }
}

internal sealed class PreviewSource(float[] samples) : ISampleProvider
{
    private int position;

    public WaveFormat WaveFormat { get; } = WaveFormat.CreateIeeeFloatWaveFormat(Track.SampleRate, 2);

    public int Read(float[] buffer, int offset, int count)
    {
        var size = Math.Min(count, samples.Length - position);
        Array.Copy(samples, position, buffer, offset, size);
        position += size;
        return size;
    }
}
