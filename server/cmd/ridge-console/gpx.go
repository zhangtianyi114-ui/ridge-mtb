package main

import (
	"encoding/json"
	"encoding/xml"
	"io"
	"math"
	"strconv"
	"strings"
	"unicode/utf8"
)

// Only normalized, ordered geometry is retained. Do not store GPX metadata,
// timestamps, names, waypoints, or extensions, even in draft revisions.
type parkGeometry struct {
	Points json.RawMessage
	Metres int
}
type parkPoint struct {
	lat, lon  int
	elevation *int
}

func coord(raw string, min, max, scale float64) (int, bool) {
	value, err := strconv.ParseFloat(strings.TrimSpace(raw), 64)
	if err != nil || math.IsNaN(value) || value < min || value > max {
		return 0, false
	}
	return int(math.Round(value * scale)), true
}
func separation(a, b parkPoint) float64 {
	const rad = math.Pi / 180000000
	x, y := math.Sin(float64(b.lat-a.lat)*rad/2), math.Sin(float64(b.lon-a.lon)*rad/2)
	h := x*x + math.Cos(float64(a.lat)*rad)*math.Cos(float64(b.lat)*rad)*y*y
	return 12742000 * math.Asin(math.Sqrt(math.Min(1, h)))
}
func geometry(raw string) (parkGeometry, bool) {
	var empty parkGeometry
	if len(raw) == 0 || len(raw) > 1<<20 || !utf8.ValidString(raw) {
		return empty, false
	}
	dec := xml.NewDecoder(strings.NewReader(strings.TrimPrefix(raw, "\ufeff")))
	var stack []string
	var points [][3]any
	var point, previous parkPoint
	var metres float64
	var root, track, segment, readingEle bool
	var namespace string
	var ele strings.Builder
	for {
		value, err := dec.Token()
		if err == io.EOF {
			break
		}
		if err != nil {
			return empty, false
		}
		switch tok := value.(type) {
		case xml.Directive:
			return empty, false
		case xml.ProcInst:
			if root || tok.Target != "xml" {
				return empty, false
			}
		case xml.StartElement:
			if len(stack) >= 32 || readingEle {
				return empty, false
			}
			name := tok.Name.Local
			depth := len(stack)
			if depth == 0 {
				if root || name != "gpx" {
					return empty, false
				}
				namespace = tok.Name.Space
				if namespace != "" && namespace != "http://www.topografix.com/GPX/1/1" && namespace != "http://www.topografix.com/GPX/1/0" {
					return empty, false
				}
				root = true
			} else if tok.Name.Space != namespace {
				if name == "trk" || name == "trkseg" || name == "trkpt" || name == "ele" {
					return empty, false
				}
				name = "_extension"
			}
			switch name {
			case "rte", "rtept":
				return empty, false
			case "trk":
				if depth != 1 || track {
					return empty, false
				}
				track = true
			case "trkseg":
				if depth != 2 || stack[1] != "trk" || segment {
					return empty, false
				}
				segment = true
			case "trkpt":
				if depth != 3 || stack[2] != "trkseg" || len(points) >= 5000 {
					return empty, false
				}
				point = parkPoint{}
				var lat, lon bool
				for _, attr := range tok.Attr {
					if attr.Name.Space != "" {
						continue
					}
					switch attr.Name.Local {
					case "lat":
						if lat {
							return empty, false
						}
						point.lat, lat = coord(attr.Value, -85.051128, 85.051128, 1e6)
						if !lat {
							return empty, false
						}
					case "lon":
						if lon {
							return empty, false
						}
						point.lon, lon = coord(attr.Value, -180, 180, 1e6)
						if !lon {
							return empty, false
						}
					}
				}
				if !lat || !lon {
					return empty, false
				}
			case "ele":
				if depth == 4 && stack[3] == "trkpt" {
					if point.elevation != nil {
						return empty, false
					}
					readingEle = true
					ele.Reset()
				}
			}
			stack = append(stack, name)
		case xml.CharData:
			if len(stack) == 0 && strings.TrimSpace(string(tok)) != "" {
				return empty, false
			}
			if readingEle {
				if ele.Len()+len(tok) > 64 {
					return empty, false
				}
				ele.Write(tok)
			}
		case xml.EndElement:
			depth := len(stack)
			if depth == 0 {
				return empty, false
			}
			switch stack[depth-1] {
			case "ele":
				if readingEle {
					n, ok := coord(ele.String(), -500, 9000, 10)
					if !ok {
						return empty, false
					}
					point.elevation = &n
					readingEle = false
				}
			case "trkpt":
				if len(points) > 0 {
					d := separation(previous, point)
					if d > 1000 || math.Abs(float64(previous.lon-point.lon)) > 180e6 {
						return empty, false
					}
					metres += d
				}
				points = append(points, [3]any{point.lat, point.lon, point.elevation})
				previous = point
			}
			stack = stack[:depth-1]
		}
	}
	if !root || len(stack) != 0 || len(points) < 2 || metres < 10 || metres > 300000 {
		return empty, false
	}
	data, err := json.Marshal(points)
	return parkGeometry{data, int(math.Round(metres))}, err == nil
}
