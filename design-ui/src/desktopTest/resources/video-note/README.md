Synthetic four-second red/blue MP4, built locally with FFmpeg (no recording, provider, or copyrighted audio).
First two seconds solid red, next two seconds solid blue, 25 FPS, 160×160. Tone variant uses a basic 440 Hz sine; silent variant removes audio.

```sh
ffmpeg -v error -y -f lavfi -i 'color=c=red:s=160x160:r=25:d=2' \
  -f lavfi -i 'color=c=blue:s=160x160:r=25:d=2' \
  -f lavfi -i 'sine=frequency=440:sample_rate=48000:duration=4' \
  -filter_complex '[0:v][1:v]concat=n=2:v=1:a=0[v]' -map '[v]' -map 2:a \
  -c:v mpeg4 -threads 2 -c:a aac -movflags +faststart -shortest tone.mp4
ffmpeg -v error -y -i tone.mp4 -an -c:v copy silent.mp4
base64 -w76 tone.mp4 >red-blue-tone.mp4.b64
base64 -w76 silent.mp4 >red-blue-silent.mp4.b64
```
