namespace ShelfWatchCompanion.Models;

public class AbsLibrary
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string MediaType { get; set; } = "book";
    public override string ToString() => Name;
}

public class AbsMetadata
{
    public string? Title { get; set; }
    public string? AuthorName { get; set; }
}

public class AbsMedia
{
    public AbsMetadata Metadata { get; set; } = new();
    public double Duration { get; set; }
    public long Size { get; set; }
}

public class AbsItem
{
    public string Id { get; set; } = "";
    public string MediaType { get; set; } = "book";
    public AbsMedia? Media { get; set; }
}
