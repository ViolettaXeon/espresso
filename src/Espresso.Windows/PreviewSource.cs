using Espresso.Audio;
using NAudio.Wave;

namespace Espresso.Windows;

internal sealed class PreviewSource(float[] samples) : IWaveProvider
{
    private int position;

    public WaveFormat WaveFormat { get; } = WaveFormat.CreateIeeeFloatWaveFormat(Track.SampleRate, 2);

    public int Read(byte[] buffer, int offset, int count)
    {
        var size = Math.Min(count, samples.Length * sizeof(float) - position);
        Buffer.BlockCopy(samples, position, buffer, offset, size);
        position += size;
        return size;
    }
}
