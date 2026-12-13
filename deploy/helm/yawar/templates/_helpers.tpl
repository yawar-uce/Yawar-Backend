{{- define "yawar.env" -}}
{{- $env := required "global.env is required (qa or production)" .Values.global.env -}}
{{- if not (has $env (list "qa" "production")) }}{{ fail (printf "global.env must be qa or production, not %q" $env) }}{{ end -}}
{{- $env -}}
{{- end -}}

{{- define "yawar.publicUrl" -}}
{{- $url := required "global.publicUrl is required" .Values.global.publicUrl -}}
{{- if not (regexMatch "^https?://[^/]+$" $url) }}{{ fail "global.publicUrl must be http(s)://host without a path or trailing slash" }}{{ end -}}
{{- $url -}}
{{- end -}}

{{/* Image of a component built by CI: (dict "root" $ "image" .Values.x.image) */}}
{{- define "yawar.image" -}}
{{- $registry := .image.registry | default .root.Values.global.image.registry -}}
{{- $tag := required (printf "%s: image tag or global.image.tag is required" .image.repository) (.image.tag | default .root.Values.global.image.tag) -}}
{{- if $registry }}{{ $registry }}/{{ end }}{{ .image.repository }}:{{ $tag }}
{{- end -}}

{{- define "yawar.labels" -}}
app.kubernetes.io/name: {{ . }}
app.kubernetes.io/part-of: yawar
{{- end -}}

{{/* Environment variable read from a Secret key: (list "NAME" "secret" "KEY") */}}
{{- define "yawar.secretEnv" -}}
- name: {{ index . 0 }}
  valueFrom:
    secretKeyRef: { name: {{ index . 1 }}, key: {{ index . 2 }} }
{{- end -}}

{{/* Query string of the JDBC URL of the database (empty by default): ?sslmode=require for RDS */}}
{{- define "yawar.dbParams" -}}
{{- with .Values.global.database.sslMode }}?sslmode={{ . }}{{ end -}}
{{- end -}}

{{/* nodeSelector and tolerations of one component (a dedicated node). Argument: the values of the component. */}}
{{- define "yawar.placement" -}}
{{- with .nodeSelector }}
nodeSelector: {{- toYaml . | nindent 2 }}
{{- end }}
{{- with .tolerations }}
tolerations: {{- toYaml . | nindent 2 }}
{{- end }}
{{- end }}
