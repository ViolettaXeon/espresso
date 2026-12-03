using System.Threading.Channels;
using Espresso.Audio;
using NAudio.Wave;

namespace Espresso.Windows;

internal sealed class PlaylistSource : IWaveProvider
{
    private readonly Channel<AudioSlice> queue = Channel.CreateBounded<AudioSlice>(2);
    private readonly CancellationToken token;
    private AudioSlice? current;
    private int position;
    private float[] scratch = [];

    public PlaylistSource(int trackCount, Func<int, Track> load,
        Func<int, Track, Track, Transition> transitionFor, CancellationToken token)
    {
        this.token = token;
        _ = ProduceAsync(trackCount, load, transitionFor);
    }

    public WaveFormat WaveFormat { get; } = WaveFormat.CreateIeeeFloatWaveFormat(Track.SampleRate, 2);

    private async Task ProduceAsync(int trackCount, Func<int, Track> load, Func<int, Track, Track, Transition> transitionFor)
    {
        try
        {
            await Task.Run(async () =>
            {
                foreach (var slice in PlaylistMix.Render(trackCount, load, transitionFor, token))
                {
                    await queue.Writer.WriteAsync(slice, token).ConfigureAwait(false);
                }
            }, token).ConfigureAwait(false);
            queue.Writer.TryComplete();
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested)
        {
            queue.Writer.TryComplete();
        }
        catch (Exception error)
        {
            queue.Writer.TryComplete(error);
        }
    }

    public int Read(byte[] buffer, int offset, int count)
    {
        var written = 0;
        try
        {
            while (written < count && !token.IsCancellationRequested)
            {
                if (current is null)
                {
                    if (!queue.Reader.WaitToReadAsync(token).AsTask().GetAwaiter().GetResult())
                        break;
                    if (!queue.Reader.TryRead(out current))
                        continue;
                    position = 0;
                }

                var length = Math.Min((count - written) / sizeof(float), current.Count - position);
                if (length == 0)
                    break;
                var sourceOffset = current.Offset + position;
                if (current.Gain == 1)
                {
                    Buffer.BlockCopy(current.Samples, sourceOffset * sizeof(float), buffer, offset + written, length * sizeof(float));
                }
                else
                {
                    if (scratch.Length < length)
                        scratch = new float[length];
                    for (var i = 0; i < length; i++)
                        scratch[i] = current.Samples[sourceOffset + i] * current.Gain;
                    Buffer.BlockCopy(scratch, 0, buffer, offset + written, length * sizeof(float));
                }

                written += length * sizeof(float);
                position += length;
                if (position == current.Count)
                    current = null;
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { }
        return written;
    }
}
