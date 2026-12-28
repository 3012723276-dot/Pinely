import SwiftUI

extension Track {
    /// Album name shown in the player metadata row.
    var nowPlayingAlbumName: String {
        (platformRef?.album ?? album.name)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Where tapping the album (name or artwork) in the player
    /// goes: NetEase tracks to the NetEase album page, QQ音乐/
    /// 汽水音乐 tracks to that platform's own album page for
    /// this artist's album. Platform tracks carry album.id 0,
    /// so without this their album was not tappable at all.
    var nowPlayingAlbumDestination: Destination? {
        if let ref = platformRef {
            guard ref.platformID == QQMusicClient.platformID
                    || ref.platformID == SodaMusicClient.platformID,
                  let albumRef = ref.albumPlaylistRef
            else { return nil }
            return .platformPlaylist(albumRef)
        }
        guard album.id > 0,
              !album.name.trimmingCharacters(
                in: .whitespacesAndNewlines).isEmpty
        else { return nil }
        return .album(album.id)
    }
}

/// Links the current track metadata to its artist and album without requiring
/// the immersive presentation to own a second navigation stack.
struct NowPlayingTrackDestinationLinks: View {
    let track: Track
    let font: Font
    let color: Color
    let onOpenDestination: (Destination) -> Void

    private var artists: [ArtistRef] {
        track.artists.filter { $0.id > 0 && !$0.name.isEmpty }
    }

    var body: some View {
        HStack(spacing: 0) {
            if artists.isEmpty {
                Text(track.artistNames)
            } else {
                ForEach(Array(artists.enumerated()), id: \.offset) { index, artist in
                    if index > 0 {
                        Text(" / ")
                    }
                    Button {
                        onOpenDestination(.artist(artist.id))
                    } label: {
                        Text(artist.name)
                            .contentShape(Rectangle())
                            .padding(.vertical, 3)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("打开歌手：\(artist.name)")
                }
            }

            if let albumDestination = track.nowPlayingAlbumDestination,
               !track.nowPlayingAlbumName.isEmpty {
                if !track.artistNames.isEmpty {
                    Text(" — ")
                }
                Button {
                    onOpenDestination(albumDestination)
                } label: {
                    Text(track.nowPlayingAlbumName)
                        .contentShape(Rectangle())
                        .padding(.vertical, 3)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(
                    "打开专辑：\(track.nowPlayingAlbumName)")
            }
        }
        .font(font)
        .foregroundStyle(color)
        .lineLimit(1)
        .accessibilityElement(children: .contain)
    }
}
