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
