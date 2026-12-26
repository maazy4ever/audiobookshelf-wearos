using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;

namespace ShelfWatchCompanion.Services;

/// <summary>
/// Dateiinhalt mit fester Content-Length (nie „chunked“) und Fortschrittsmeldung.
/// Die Rückmeldung wird nach jedem Block mit der Zahl gesendeter Bytes aufgerufen.
/// </summary>
internal sealed class ProgressFileContent : HttpContent
{
    private readonly Stream _source;
    private readonly long _length;
    private readonly Action<long> _onSent;

    public ProgressFileContent(Stream source, Action<long> onSent)
    {
        _source = source;
        _length = source.Length;
        _onSent = onSent;
        Headers.ContentLength = _length;
        Headers.ContentType = new MediaTypeHeaderValue("application/octet-stream");
    }

    protected override bool TryComputeLength(out long length)
    {
        length = _length;
        return true;
    }

    protected override Task SerializeToStreamAsync(Stream stream, TransportContext? context) =>
        SerializeToStreamAsync(stream, context, CancellationToken.None);

    protected override async Task SerializeToStreamAsync(Stream stream, TransportContext? context, CancellationToken ct)
    {
        var buffer = new byte[64 * 1024];
        long sent = 0;
        int n;
        while ((n = await _source.ReadAsync(buffer, ct)) > 0)
        {
            await stream.WriteAsync(buffer.AsMemory(0, n), ct);
            sent += n;
            _onSent(sent);
        }
    }
}
