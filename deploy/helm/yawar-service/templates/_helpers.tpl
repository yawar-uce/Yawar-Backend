{{- define "yawar-service.name" -}}
{{- default .Chart.Name .Values.nameOverride -}}
{{- end -}}

{{- define "yawar-service.image" -}}
{{- $global := (.Values.global).image | default dict -}}
{{- $registry := .Values.image.registry | default $global.registry -}}
{{- $tag := required (printf "%s: image.tag or global.image.tag is required" (include "yawar-service.name" .)) (.Values.image.tag | default $global.tag) -}}
{{- $repository := required "image.repository is required" .Values.image.repository -}}
{{- if $registry }}{{ $registry }}/{{ end }}{{ $repository }}:{{ $tag }}
{{- end -}}
