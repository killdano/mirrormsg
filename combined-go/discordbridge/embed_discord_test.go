package discordbridge

import (
	"encoding/json"
	"testing"

	"github.com/bwmarrin/discordgo"
)

// The embeds are shaped as Discord sends them; ids and names are made up.
const (
	youTubeEmbed = `{"type":"video","url":"https://www.youtube.com/watch?v=AAAAAAAAAAA","title":"A video",
		"provider":{"name":"YouTube","url":"https://www.youtube.com"},
		"thumbnail":{"url":"https://i.ytimg.com/vi/AAAAAAAAAAA/maxresdefault.jpg",
			"proxy_url":"https://images-ext-1.discordapp.net/external/sig/https/i.ytimg.com/vi/AAAAAAAAAAA/maxresdefault.jpg"},
		"video":{"url":"https://www.youtube.com/embed/AAAAAAAAAAA","width":1280,"height":720}}`
	playerEmbed = `{"type":"video","url":"https://vimeo.com/1","title":"A video",
		"thumbnail":{"url":"https://i.vimeocdn.com/video/1-d_1280"},
		"video":{"url":"https://player.vimeo.com/video/1?autoplay=1","width":1280,"height":720}}`
	fileEmbed = `{"type":"video","url":"https://example.com/clip.mp4",
		"thumbnail":{"url":"https://example.com/clip.jpg"},
		"video":{"url":"https://example.com/clip.mp4","width":640,"height":360}}`
	proxiedEmbed = `{"type":"video","url":"https://example.com/v/1",
		"video":{"url":"https://example.com/files/1",
			"proxy_url":"https://images-ext-1.discordapp.net/external/sig/https/example.com/files/1"}}`
	gifEmbed = `{"type":"gifv","url":"https://tenor.com/view/x-gif-1",
		"thumbnail":{"url":"https://media.tenor.com/x/x.png"},
		"video":{"url":"https://media.tenor.com/x/x.mp4",
			"proxy_url":"https://images-ext-1.discordapp.net/external/sig/https/media.tenor.com/x/x.mp4"}}`
)

func linked(t *testing.T, content string, embeds ...string) *discordgo.Message {
	t.Helper()
	m := &discordgo.Message{ID: "1", ChannelID: "2", Content: content}
	for _, s := range embeds {
		e := &discordgo.MessageEmbed{}
		if err := json.Unmarshal([]byte(s), e); err != nil {
			t.Fatal(err)
		}
		m.Embeds = append(m.Embeds, e)
	}
	return m
}

func TestEmbedMedia(t *testing.T) {
	for _, c := range []struct {
		name    string
		content string
		embeds  []string
		format  string // "" = no media: the message stays its text
		mime    string
		media   string
		poster  string
		text    string
	}{
		{"YouTube link: the phone looks it up", "https://www.youtube.com/watch?v=AAAAAAAAAAA", []string{youTubeEmbed},
			"", "", "", "", "https://www.youtube.com/watch?v=AAAAAAAAAAA"},
		{"short YouTube link with words", "look https://youtu.be/AAAAAAAAAAA?si=x", []string{youTubeEmbed},
			"", "", "", "", "look https://youtu.be/AAAAAAAAAAA?si=x"},
		{"YouTube with no link in the text", "", []string{youTubeEmbed},
			"IMAGE", "image/jpeg", "https://i.ytimg.com/vi/AAAAAAAAAAA/maxresdefault.jpg", "", ""},
		{"another site's player page", "https://vimeo.com/1", []string{playerEmbed},
			"IMAGE", "image/jpeg", "https://i.vimeocdn.com/video/1-d_1280", "", "https://vimeo.com/1"},
		{"a video file", "watch https://example.com/clip.mp4", []string{fileEmbed},
			"VIDEO", "video/mp4", "https://example.com/clip.mp4", "https://example.com/clip.jpg", "watch"},
		{"a file only the proxy vouches for", "https://example.com/v/1", []string{proxiedEmbed},
			"VIDEO", "video/mp4", "https://example.com/files/1", "", ""},
		{"a picker's GIF", "https://tenor.com/view/x-gif-1", []string{gifEmbed},
			"IMAGE", "image/gif", "https://media.tenor.com/x/x.mp4", "", ""},
		{"a video file after a YouTube link", "https://youtu.be/AAAAAAAAAAA https://example.com/clip.mp4",
			[]string{youTubeEmbed, fileEmbed},
			"VIDEO", "video/mp4", "https://example.com/clip.mp4", "https://example.com/clip.jpg", "https://youtu.be/AAAAAAAAAAA"},
	} {
		t.Run(c.name, func(t *testing.T) {
			b := &Bridge{}
			info := b.buildOutMsg(linked(t, c.content, c.embeds...)).MessageInfo[0]
			if info.MessageContent.Content != c.text {
				t.Errorf("text %q, want %q", info.MessageContent.Content, c.text)
			}
			mc := info.MediaContent
			if c.format == "" {
				if mc != nil {
					t.Errorf("media %+v, want none", *mc)
				}
				return
			}
			if mc == nil {
				t.Fatal("no media")
			}
			if want := (outMediaContent{c.format, c.mime, c.media, c.poster}); *mc != want {
				t.Errorf("media %+v, want %+v", *mc, want)
			}
		})
	}
}

func TestYouTubeVideo(t *testing.T) {
	for u, want := range map[string]bool{
		"https://www.youtube.com/watch?v=AAAAAAAAAAA":              true,
		"https://m.youtube.com/watch?app=desktop&v=AAAAAAAAAAA":    true,
		"https://youtu.be/AAAAAAAAAAA?t=5":                         true,
		"https://youtube.com/shorts/AAAAAAAAAAA":                   true,
		"https://www.youtube.com/embed/AAAAAAAAAAA":                true,
		"https://www.youtube-nocookie.com/embed/AAAAAAAAAAA":       true,
		"https://www.youtube.com/playlist?list=PLAAAAAAAAAAAAAAAA": false,
		"https://www.youtube.com/@someone":                         false,
		"https://notyoutube.com/watch?v=AAAAAAAAAAA":               false,
		"https://example.com/clip.mp4":                             false,
	} {
		if got := youTubeVideo.MatchString(u); got != want {
			t.Errorf("%s: %v, want %v", u, got, want)
		}
	}
}
