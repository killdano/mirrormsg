package watchimage

import (
	"encoding/json"
	"image"
	"image/color"
	"math"
	"testing"
)

// A made-up sky: a vertical blue-to-peach gradient with soft clouds. No flat areas.
func skyForTest(w, h int) image.Image {
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	top := [3]float64{60, 110, 200}
	bot := [3]float64{250, 190, 150}
	clouds := [][3]float64{{0.25, 0.3, 0.12}, {0.6, 0.25, 0.16}, {0.8, 0.5, 0.1}}
	for y := 0; y < h; y++ {
		t := float64(y) / float64(h-1)
		for x := 0; x < w; x++ {
			var c [3]float64
			for i := range c {
				c[i] = top[i]*(1-t) + bot[i]*t
			}
			for _, b := range clouds {
				dx := float64(x)/float64(w) - b[0]
				dy := (float64(y)/float64(h) - b[1]) * 1.6
				a := math.Exp(-(dx*dx + dy*dy) / (2 * b[2] * b[2]))
				for i := range c {
					c[i] = c[i]*(1-0.8*a) + 255*0.8*a
				}
			}
			img.Set(x, y, color.RGBA{uint8(c[0]), uint8(c[1]), uint8(c[2]), 255})
		}
	}
	return img
}

// A made-up dark-mode screen: a flat near-black background (not a palette color),
// flat grey and blue panels, white bars of "text".
func darkScreenForTest(w, h int) image.Image {
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	bg, grey, blue, ink := color.RGBA{18, 18, 20, 255}, color.RGBA{45, 45, 52, 255},
		color.RGBA{30, 110, 230, 255}, color.RGBA{235, 235, 240, 255}
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			c := bg
			band := y % 90
			if band >= 10 && band < 70 {
				if (y/90)%2 == 0 && x >= 60 && x < w-80 {
					c = grey
				} else if (y/90)%2 == 1 && x >= 120 && x < w-20 {
					c = blue
				}
				if c != bg && band%20 >= 6 && band%20 < 14 && (x/6)%5 != 4 && x%60 < 50 {
					c = ink
				}
			}
			img.Set(x, y, c)
		}
	}
	return img
}

func compressedSize(t *testing.T, img image.Image, edge, strength int) int {
	t.Helper()
	SetConfig(0.72, 0.94, 16, 16, true, true, edge, strength, 100)
	js, err := Encode(encodePNG(t, img), Options{MaxW: 200, MaxH: 4000, MaxBytes: 48000,
		Palettize: true, AutoDepth: true, MaxDepth: Depth4, Coverage: 0.94, CompressFit: true})
	if err != nil {
		t.Fatal(err)
	}
	var r WatchImageResult
	if err := json.Unmarshal([]byte(js), &r); err != nil {
		t.Fatal(err)
	}
	if r.EstCompressed <= 0 {
		t.Fatalf("no compressed estimate in %s", js[:80])
	}
	return r.EstCompressed
}

// Solid flat areas leaves a picture with no flat areas alone, and roughly halves
// one whose flat background isn't a palette color.
func TestSolidFlatAreas(t *testing.T) {
	saved := [...]int{cfgDitherEdge, cfgDitherStrength, cfgDitherIntensity}
	savedOn, savedFit := cfgDither, cfgCompressFit
	savedCov := [...]float64{cfgThumbCoverage, cfgFullCoverage}
	savedCap := [...]BitDepth{cfgThumbCap, cfgFullCap}
	t.Cleanup(func() {
		cfgDitherEdge, cfgDitherStrength, cfgDitherIntensity = saved[0], saved[1], saved[2]
		cfgDither, cfgCompressFit = savedOn, savedFit
		cfgThumbCoverage, cfgFullCoverage = savedCov[0], savedCov[1]
		cfgThumbCap, cfgFullCap = savedCap[0], savedCap[1]
	})

	sky := skyForTest(400, 300)
	all, solid := compressedSize(t, sky, DitherAllEdge, DitherAllStrength),
		compressedSize(t, sky, SolidFlatEdge, SolidFlatStrength)
	if d := math.Abs(float64(solid-all)) / float64(all); d > 0.03 {
		t.Errorf("sky: solid flat areas changed the size by %.0f%% (%d -> %d), want under 3%%", d*100, all, solid)
	}

	dark := darkScreenForTest(400, 700)
	all, solid = compressedSize(t, dark, DitherAllEdge, DitherAllStrength),
		compressedSize(t, dark, SolidFlatEdge, SolidFlatStrength)
	if float64(solid) > 0.7*float64(all) {
		t.Errorf("dark screen: solid flat areas %d bytes vs %d dithering everything, want under 70%%", solid, all)
	}
	t.Logf("dark screen: %d -> %d bytes", all, solid)
}
