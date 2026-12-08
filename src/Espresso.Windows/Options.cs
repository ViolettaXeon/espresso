using Espresso.Audio;

namespace Espresso.Windows;

internal static class Options
{
    public static readonly string[] Presets =
    [
        "Auto", "Personalizada", "Fade", "Crescendo", "Fusión", "Onda grave", "Fundido gradual",
        "Corte", "Disolución", "Impulso", "Eco cálido", "Sin transición",
        "Superposición · graves al inicio", "Superposición · paso alto", "Fundido de 5 s · paso bajo",
        "Fundido de 5 s · filtros cruzados", "Bucle de 4 pulsos · eco", "Bucle de 1 pulso · reverberación",
        "Mashup · entrada progresiva"
    ];

    public static readonly string[] Volumes =
    [
        "Crossfade suave", "Superposición", "Fade in fade out", "Corte con fade out", "Corte con fade in",
        "Corte central", "Personalizar…", "Entrada progresiva con corte"
    ];

    public static readonly string[] Equalizers =
    [
        "Ninguno", "Intercambio de graves central", "Intercambio de graves final", "Intercambio de graves inicial",
        "Desvanecimiento de 3 bandas", "Corte de bajo rápido", "Corte de bajo largo", "Personalizar…"
    ];

    public static readonly string[] Filters =
    [
        "Ninguno", "Filtro de paso bajo en salida", "Filtro de paso bajo en ingreso",
        "Filtro de paso bajo en ingreso, filtro de paso bajo en salida",
        "Filtro de paso bajo en ingreso, filtro de paso alto en salida",
        "Filtro de paso alto en salida", "Filtro de paso alto en ingreso",
        "Filtro de paso alto en ingreso, filtro de paso alto en salida",
        "Filtro de paso alto en ingreso, filtro de paso bajo en salida",
        "Filtro de paso alto a mitad de salida", "Salida con ruido progresivo", "Personalizar…"
    ];

    public static readonly string[] Effects =
    [
        "Ninguno", "Salida central con reverberación", "Corte final con reverberación", "Salida final con reverberación",
        "Corte final con eco de ½", "Salida final con eco de ½", "Corte final con eco de ¾", "Salida final con eco de ¾",
        "Corte final con eco de 1", "Salida final con eco de 1", "Corte final con retraso de ½", "Corte final con retraso de ¾"
    ];

    public static readonly int[] Beats = [0, 1, 2, 4, 8, 16];
    public static readonly int[] Bars = [1, 2, 4, 8, 16];
}

internal sealed record Project(int Version, string? TrackA, string? TrackB, Transition Settings,
    PlaylistProject? Playlist = null);
internal sealed record PlaylistProject(string Name, PlaylistFile[] Tracks, SavedMix[] Mixes);
internal sealed record PlaylistFile(Guid Id, string? Path, YouTubeCatalogEntry? Online = null);
internal sealed record SavedMix(Guid From, Guid To, Transition Settings);
internal sealed record PlaylistItem(Guid Id, string Path, TrackTiming Timing, YouTubeCatalogEntry? Online = null)
{
    public string Name => Online?.Label ?? System.IO.Path.GetFileNameWithoutExtension(Path);
}
