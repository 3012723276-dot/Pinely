import Foundation
import Testing
@testable import KiteCore

/// Beta17: QQ created playlists.
@Suite("Beta17: QQ created playlists")
struct Beta17Tests {
    @Test func qqMydissEncryptedCreatorNeverDemotes() throws {
        // Beta16 device shape: creator block carries only
        // encrypted uins. Extracting their digits and comparing
        // with the account uin demoted Kite/凛江劍起雪 to
        // subscribed, so Library's 创建区 showed only 我喜欢.
        let json = """
        {"code":0,"data":{
          "creator":{"encrypt_uin":"owq8x7y6z5","hostuin":"a1b2c3"},
          "mymusic":[{"dissid":"1","dissname":"我喜欢","songnum":366}],
          "mydiss":{"num":2,"list":[
            {"dissid":"2","dissname":"Kite","songnum":10,
             "uin":"owq8x7y6z5"},
            {"dissid":"3","dissname":"凛江劍起雪","songnum":5}
          ]}}}
        """
        let result = try QQMusicClient.parseUserPlaylists(
            Data(json.utf8), ownUin: "12345")
        #expect(result.created.map(\.title)
                == ["我喜欢", "Kite", "凛江劍起雪"])
        #expect(result.subscribed.isEmpty)
        #expect(result.classificationBasis.first?
            .contains("主页creator纯数字uin无") == true)
    }

    @Test func qqCreatedByUinDiagnostics() {
        let json = """
        {"req_1":{"code":0,"data":{"v_playlist":[
          {"dirId":201,"dirName":"我喜欢","tid":9001}]}}}
        """
        let note = QQMusicClient.createdByUinDiagnostics(
            Data(json.utf8))
        #expect(note.contains("code=0"))
        #expect(note.contains("v_playlist共1条"))
        #expect(note.contains("dirId"))
    }

    @Test func listeningStatsBackupRoundTripAndMergeDedupes() throws {
        let a = ListeningStatsStore.Event(
            date: Date(timeIntervalSince1970: 100), trackID: 1,
            trackName: "A", artistNames: "X", albumName: "",
            artworkURL: nil, seconds: 60, platform: "qqmusic")
        let b = ListeningStatsStore.Event(
            date: Date(timeIntervalSince1970: 200), trackID: 2,
            trackName: "B", artistNames: "Y", albumName: "",
            artworkURL: nil, seconds: 30, platform: "netease")
        let data = try ListeningStatsBackup.encode(events: [b, a], scope: "guest")
        let decoded = try ListeningStatsBackup.decode(data)
        #expect(decoded.map(\.id) == [b.id, a.id])
        // Importing the same backup again adds nothing.
        let merged = ListeningStatsStore.merged(
            existing: [a], incoming: decoded, capacity: 10)
        #expect(merged.map(\.id) == [a.id, b.id])
        #expect(ListeningStatsStore.merged(
            existing: merged, incoming: decoded, capacity: 10).count == 2)
    }

    @Test func listeningStatsBackupRejectsForeignFile() {
        #expect(throws: ListeningStatsBackup.BackupError.self) {
            try ListeningStatsBackup.decode(Data("{}".utf8))
        }
    }

    @Test func qqCategorizedSearchParsesSingerAndAlbum() throws {
        // Shapes verified live 2026-12-25 (search_type 1/2).
        let singer = """
        {"req_1":{"code":0,"data":{"body":{"singer":{"list":[
        {"singerMID":"001XJMN03JDuNs","singerName":"侯天乐",
         "singerPic":"http://y.gtimg.cn/T001.jpg","songNum":14,
         "albumNum":10}]},"song":{"list":[]},"album":{"list":[]},
        "songlist":{"list":[]}},"meta":{"sum":1}}}}
        """
        let r1 = try QQMusicClient.parseMusicuSearch(Data(singer.utf8))
        #expect(r1.artists.first?.name == "侯天乐")
        #expect(r1.artists.first?.trackCount == 14)
        #expect(r1.artists.first?.avatarURL?.hasPrefix("https://") == true)
        let album = """
        {"req_1":{"code":0,"data":{"body":{"album":{"list":[
        {"albumMID":"001RtsQr3QV2zO","albumName":"冬",
         "albumPic":"http://y.gtimg.cn/T002.jpg"}]},
        "song":{"list":[]},"singer":{"list":[]},
        "songlist":{"list":[
        {"dissid":"9578603072","dissname":"其实","imgurl":"https://x/y.jpg"}]}
        },"meta":{"sum":2}}}}
        """
        let r2 = try QQMusicClient.parseMusicuSearch(Data(album.utf8))
        #expect(r2.albums.first?.playlistID == "album:001RtsQr3QV2zO")
        #expect(r2.playlists.first?.playlistID == "9578603072")
    }

    @Test func qqFilteredSearchIsBlockedNotEmpty() throws {
        // Risk-filter shape (verified live on Android
        // 2026-12-26): code 2001, is_filter -12, lists empty.
        // It must read as blocked so search retries anonymously
        // and falls back to smartbox, not as "没有找到歌手".
        let filtered = """
        {"req_1":{"code":2001,"data":{"body":{
        "song":{"list":[]},"singer":{"list":[]},
        "album":{"list":[]},"songlist":{"list":[]}},
        "meta":{"sum":0,"is_filter":-12}}}}
        """
        let outcome = try QQMusicClient.parseMusicuSearchOutcome(
            Data(filtered.utf8))
        #expect(outcome.blocked)
        #expect(outcome.filtered)
        #expect(outcome.code == 2001)
        #expect(outcome.isFilter == -12)
        // Direct callers still get the explicit error.
        #expect(throws: QQMusicClient.ClientError.self) {
            try QQMusicClient.parseMusicuSearch(Data(filtered.utf8))
        }
        // Genuine no-match is not blocked.
        let empty = """
        {"req_1":{"code":0,"data":{"body":{
        "song":{"list":[]},"singer":{"list":[]},
        "album":{"list":[]},"songlist":{"list":[]}},
        "meta":{"sum":0,"is_filter":0}}}}
        """
        #expect(try !QQMusicClient.parseMusicuSearchOutcome(
            Data(empty.utf8)).blocked)
    }

    @Test func qqSmartboxParsesSingerRows() throws {
        // data.singer.itemlist mid/name/pic (verified live on
        // Android 2026-12-26): the 歌手-tab fallback source.
        let json = """
        {"code":0,"data":{
        "song":{"itemlist":[]},
        "album":{"itemlist":[]},
        "singer":{"itemlist":[
          {"mid":"0025NhlN2yWrP4","name":"周杰伦",
           "pic":"http://y.gtimg.cn/T001.jpg"}]}}}
        """
        let result = try QQMusicClient.parseSmartboxSearch(
            Data(json.utf8))
        #expect(result.artists.first?.artistID == "0025NhlN2yWrP4")
        #expect(result.artists.first?.name == "周杰伦")
        #expect(result.artists.first?.avatarURL?
            .hasPrefix("https://") == true)
    }

    @Test func sodaCategorizedSearchParsesArtistAndAlbum() throws {
        // entity shapes verified live 2026-12-25 (search/all).
        let payload = """
        {"result_groups":[
        {"id":"artists","data":[{"entity":{"artist":{
          "id":"7340898924264212481","name":"侯天乐",
          "count_tracks":224,"count_albums":133,
          "url_avatar":{"uri":"a/b","urls":["https://p3-luna.douyinpic.com/img/"],
          "template_prefix":"tplv-b829550vbb"}}}}]},
        {"id":"albums","data":[{"entity":{"album":{
          "id":"7562011773537847315","name":"爱",
          "artists":[{"id":"7340898924264212481","name":"侯天乐"}],
          "url_cover":{"uri":"c/d","urls":["https://p3-luna.douyinpic.com/img/"],
          "template_prefix":"tplv-b829550vbb"}}}}]},
        {"id":"tracks","data":[{"entity":{"track":{
          "id":"1","name":"其实","artists":[{"name":"侯天乐"}],
          "album":{"id":"9","name":"其实"}}}}]}
        ]}
        """
        let r = try SodaMusicClient.parseSearch(Data(payload.utf8))
        #expect(r.artists.first?.name == "侯天乐")
        #expect(r.artists.first?.trackCount == 224)
        #expect(r.albums.count == 1)
        #expect(r.albums.first?.playlistID == "album:7562011773537847315")
        #expect(r.tracks.count == 1)
    }
}
