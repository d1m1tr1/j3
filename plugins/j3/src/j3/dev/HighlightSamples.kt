package j3.dev

/**
 * One sample of a language for the dev check `highlight`: [name] as the spec says it, the [file] it is written to
 * (a name only), the [fence] word a chat block would carry (empty for a file a fence never names), the file name
 * [chat] that word stands for, and whether j3 has a grammar for it ([grammar]): a sample without one is drawn plain.
 * [least] is how many colours other than plain text it must have where it is looked at; fewer than two only where
 * the grammar draws the rest otherwise (Markdown's headings are bold) or has little to colour.
 */
data class HighlightSample(val name: String, val file: String, val fence: String, val chat: String?, val grammar: Boolean, val code: String, val least: Int = 2)

private fun s(name: String, file: String, fence: String, chat: String?, code: String, grammar: Boolean = true, least: Int = 2) =
  HighlightSample(name, file, fence, chat, grammar, code.trimIndent(), least)

/** A file a fence does not name: it is looked at in a tab and in a diff only. */
private fun f(name: String, file: String, code: String, grammar: Boolean = true, least: Int = 2) = HighlightSample(name, file, "", null, grammar, code.trimIndent(), least)

/** A sample for each language, framework and file of the spec's part B, in its order. */
val HIGHLIGHT_SAMPLES: List<HighlightSample> = listOf(
  s("TypeScript", "sample.ts", "ts", "a.ts", """
    // Resolve a draft by its token
    export async function resolve(token: string): Promise<Draft | null> {
      const found = await links.find(token, { limit: 10 });
      return found ?? null;
    }"""),
  s("TSX", "Sample.tsx", "tsx", "a.tsx", """
    export function Badge({ count }: { count: number }) {
      return <span className="badge">{count > 99 ? "99+" : count}</span>;
    }"""),
  s("JavaScript", "sample.js", "js", "a.js", """
    // Count the words
    const words = (text) => text.split(/\s+/).length;
    module.exports = { words, limit: 42 };"""),
  s("JSX", "Sample.jsx", "jsx", "a.jsx", """
    export default function Hello({ name }) {
      return <h1 title="greeting">Hello, {name}!</h1>;
    }"""),
  s("Python", "sample.py", "python", "a.py", """
    # Read the settings
    def load(path: str, retries: int = 3) -> dict:
        with open(path) as f:
            return json.loads(f.read())"""),
  s("Go", "sample.go", "go", "a.go", """
    // Sum adds the numbers.
    func Sum(values []int) int {
    	total := 0
    	for _, v := range values { total += v }
    	return total
    }"""),
  s("Rust", "sample.rs", "rust", "a.rs", """
    /// Parse a port.
    fn parse(text: &str) -> Result<u16, String> {
        text.trim().parse::<u16>().map_err(|e| format!("bad port: {e}"))
    }"""),
  s("Java", "Sample.java", "java", "a.java", """
    // A greeting
    public final class Sample {
      public static String greet(String name) { return "Hello, " + name + 1; }
    }"""),
  s("Kotlin", "Sample.kt", "kotlin", "a.kt", """
    // A greeting
    fun greet(name: String, times: Int = 2): String =
      "Hello, ${'$'}name".repeat(times)"""),
  s("Swift", "Sample.swift", "swift", "a.swift", """
    // A greeting
    func greet(_ name: String, times: Int = 2) -> String {
        return String(repeating: "Hello, \(name) ", count: times)
    }"""),
  s("Objective-C", "Sample.m", "objc", "a.m", """
    // A greeting
    @implementation Greeter
    - (NSString *)greet:(NSString *)name { return [NSString stringWithFormat:@"Hello, %@ %d", name, 42]; }
    @end"""),
  s("C", "sample.c", "c", "a.c", """
    #include <stdio.h>
    /* Print a number */
    int main(void) { printf("%d\n", 42); return 0; }"""),
  s("C++", "sample.cpp", "cpp", "a.cpp", """
    #include <vector>
    // Sum the values
    template <typename T> T sum(const std::vector<T>& v) { T s{}; for (auto x : v) s += x; return s; }"""),
  s("C#", "Sample.cs", "csharp", "a.cs", """
    // A greeting
    public static class Greeter {
        public static string Greet(string name) => $"Hello, {name} {42}";
    }"""),
  s("PHP", "sample.php", "php", "a.php", """
    <?php
    // A greeting
    function greet(string ${'$'}name): string { return "Hello, " . ${'$'}name . 42; }"""),
  s("Ruby", "sample.rb", "ruby", "a.rb", """
    # A greeting
    def greet(name, times: 2)
      "Hello, #{name} " * times
    end"""),
  s("Dart", "sample.dart", "dart", "a.dart", """
    // A greeting
    String greet(String name, {int times = 2}) {
      return 'Hello, ${'$'}name ' * times;
    }"""),
  s("Scala", "Sample.scala", "scala", "a.scala", """
    // A greeting
    object Greeter { def greet(name: String): String = s"Hello, ${'$'}name" + 42 }""", least = 3),
  s("Elixir", "sample.ex", "elixir", "a.ex", """
    # A greeting
    defmodule Greeter do
      def greet(name), do: "Hello, #{name} #{42}"
    end""", least = 3),
  s("HEEx", "sample.html.heex", "heex", "a.heex", """
    <%# A greeting %>
    <h1 class="title">Hello, <%= @name %></h1>
    <%= if @count > 42 do %><p>Many</p><% end %>""", least = 3),
  s("Haskell", "Sample.hs", "haskell", "a.hs", """
    -- A greeting
    greet :: String -> String
    greet name = "Hello, " ++ name ++ show 42""", least = 3),
  s("Zig", "sample.zig", "zig", "a.zig", """
    // A greeting
    pub fn main() void { std.debug.print("Hello {d}\n", .{42}); }""", least = 3),
  s("Lua", "sample.lua", "lua", "a.lua", """
    -- A greeting
    local function greet(name) return "Hello, " .. name .. 42 end
    print(greet("j3"))"""),
  s("R", "sample.r", "r", "a.r", """
    # A greeting
    greet <- function(name, times = 2) paste("Hello,", name, times)
    print(greet("j3"))"""),
  s("Perl", "sample.pl", "perl", "a.pl", """
    # A greeting
    sub greet { my (${'$'}name) = @_; return "Hello, ${'$'}name " . 42; }
    print greet("j3");"""),
  s("Shell", "sample.sh", "bash", "a.sh", """
    # Build and test
    for target in app tests; do
      ./bazel.cmd build "//${'$'}target" --jobs=8 || exit 1
    done"""),
  s("PowerShell", "sample.ps1", "powershell", "a.ps1", """
    # A greeting
    function Get-Greeting([string]${'$'}Name) { return "Hello, ${'$'}Name " + 42 }
    Get-Greeting -Name 'j3'"""),
  s("SQL", "sample.sql", "sql", "a.sql", """
    -- Open drafts
    SELECT id, title FROM drafts WHERE state = 'open' AND views > 10 ORDER BY id;"""),
  s("HTML", "sample.html", "html", "a.html", """
    <!-- A link -->
    <a href="https://example.com" class="link">Open</a>
    <input type="number" value="42">"""),
  s("CSS", "sample.css", "css", "a.css", """
    /* A badge */
    .badge { color: #3574f0; padding: 4px 8px; border-radius: 6px; }"""),
  s("SCSS", "sample.scss", "scss", "a.scss", """
    // A badge
    ${'$'}accent: #3574f0;
    .badge { color: ${'$'}accent; &:hover { opacity: 0.8; } }"""),
  s("Less", "sample.less", "less", "a.less", """
    // A badge
    @accent: #3574f0;
    .badge { color: @accent; .rounded(6px); }"""),
  s("JSON", "sample.json", "json", "a.json", """
    { "name": "j3", "version": 42, "private": true,
      "tags": ["agents", null] }"""),
  s("JSON5", "sample.json5", "json5", "a.json5", """
    // Settings
    { name: 'j3', version: 42, tags: ['agents',], }"""),
  s("JSONC", "sample.jsonc", "jsonc", "a.jsonc", """
    // Settings
    { "name": "j3", "version": 42 }"""),
  s("YAML", "sample.yaml", "yaml", "a.yml", """
    # The build
    name: build
    on: [push]
    jobs: { test: { timeout-minutes: 30, runs-on: "macos-latest" } }"""),
  s("TOML", "sample.toml", "toml", "a.toml", """
    # The package
    [package]
    name = "j3"
    version = 42"""),
  s("XML", "sample.xml", "xml", "a.xml", """
    <!-- A plugin -->
    <idea-plugin id="j3" version="42"><name>j3</name></idea-plugin>"""),
  s("Markdown", "sample.md", "markdown", "a.md", """
    # A heading
    Some **bold** text, `code` and a [link](https://example.com).""", least = 1),
  s("MDX", "sample.mdx", "mdx", "a.mdx", """
    import { Chart } from './chart'
    # A heading
    <Chart values={[1, 2, 42]} />"""),
  s("Dockerfile", "Dockerfile", "dockerfile", "Dockerfile", """
    # The image
    FROM eclipse-temurin:21-jre
    COPY build/app.jar /app.jar
    ENTRYPOINT ["java", "-jar", "/app.jar"]"""),
  s("Makefile", "sample.mk", "makefile", "Makefile", """
    # Build
    build: deps
    	go build -o bin/app ./cmd/app
    .PHONY: build"""),
  s("CMake", "CMakeLists.txt", "cmake", "a.cmake", """
    # The project
    cmake_minimum_required(VERSION 3.20)
    project(app LANGUAGES CXX)
    add_executable(app main.cpp)"""),
  s("Bazel", "BUILD.bazel", "starlark", "a.bzl", """
    # The library
    kt_jvm_library(
        name = "j3",
        srcs = glob(["src/**/*.kt"]),
    )"""),
  s("Gradle (Groovy)", "build.gradle", "gradle", "a.gradle", """
    // The build
    plugins { id 'java' }
    dependencies { implementation 'org.slf4j:slf4j-api:2.0.13' }"""),
  s("Gradle (Kotlin)", "build.gradle.kts", "kts", "a.kts", """
    // The build
    plugins { kotlin("jvm") version "2.1.0" }
    dependencies { implementation("org.slf4j:slf4j-api:2.0.13") }"""),
  s("Terraform", "main.tf", "terraform", "a.tf", """
    # A bucket
    resource "aws_s3_bucket" "logs" {
      bucket = "j3-logs"
      count  = 2
    }"""),
  s("HCL", "sample.hcl", "hcl", "a.hcl", """
    # A job
    job "web" {
      count = 3
    }"""),
  s("Nginx", "nginx.conf", "nginx", "nginx.conf", """
    # A server
    server {
      listen 80;
      server_name example.com;
      location / {
        proxy_pass http://app:8080;
        proxy_set_header Host ${'$'}host;
      }
    }""", least = 3),
  s("GraphQL", "schema.graphql", "graphql", "a.graphql", """
    # A draft
    type Draft { id: ID! title: String @deprecated(reason: "old") views(limit: Int = 10): Int }""", least = 3),
  s("Protocol Buffers", "draft.proto", "proto", "a.proto", """
    // A draft
    syntax = "proto3";
    message Draft { string id = 1; int32 views = 2; }""", least = 3),
  s(".env", ".env", "dotenv", ".env", """
    # Settings
    PORT=8080
    API_URL="https://example.com" """),
  s("INI", "sample.ini", "ini", "a.ini", """
    ; Settings
    [server]
    port = 8080"""),
  s("Diff", "sample.diff", "diff", "a.diff", """
    --- a/x.kt
    +++ b/x.kt
    @@ -1,2 +1,2 @@
    -val a = 1
    +val a = 2""", least = 0),
  s("Vue", "Sample.vue", "vue", "a.vue", """
    <template><span class="badge">{{ count }}</span></template>
    <script setup lang="ts">
    const count = ref(42)
    </script>"""),
  s("Svelte", "Sample.svelte", "svelte", "a.svelte", """
    <script>let count = 42;</script>
    <button on:click={() => count++}>{count}</button>""", least = 3),
  s("Astro", "Sample.astro", "astro", "a.astro", """
    ---
    const title = "j3";
    ---
    <h1>{title}</h1>""", least = 3),
  s("Angular template", "sample.component.html", "html", "a.html", """
    <!-- A list -->
    <li *ngFor="let item of items" [class.done]="item.done">{{ item.title }}</li>"""),
  s("Razor", "Sample.cshtml", "razor", "a.cshtml", """
    @* A greeting *@
    <h1>Hello, @Model.Name</h1>
    @if (Model.Count > 42) { <p>Many</p> }"""),
  s("Blade", "sample.blade.php", "blade", "a.blade.php", """
    {{-- A greeting --}}
    <h1>Hello, {{ ${'$'}name }}</h1>
    @if (${'$'}count > 42) <p>Many</p> @endif""", least = 3),
  s("Twig", "sample.twig", "twig", "a.twig", """
    {# A greeting #}
    <h1>Hello, {{ name|upper }}</h1>
    {% if count > 42 %}<p>Many</p>{% endif %}"""),
  s("ERB", "sample.html.erb", "erb", "a.erb", """
    <%# A greeting %>
    <h1>Hello, <%= @name %></h1>
    <% if @count > 42 %><p>Many</p><% end %>""", least = 3),
  s("Jinja", "sample.j2", "jinja", "a.jinja", """
    {# A greeting #}
    <h1>Hello, {{ name }}</h1>
    {% if count > 42 %}<p>Many</p>{% endif %}""", least = 3),
  s("Nix", "default.nix", "nix", "a.nix", """
    # A shell
    { pkgs ? import <nixpkgs> {} }:
    pkgs.mkShell { buildInputs = [ pkgs.git ]; version = 42; name = "j3"; }""", least = 3),
  s("Solidity", "Counter.sol", "solidity", "a.sol", """
    // A counter
    contract Counter { uint256 public count = 42; function inc() public { count += 1; } }""", least = 3),
  s("OCaml", "greet.ml", "ocaml", "a.ml", """
    (* A greeting *)
    let greet name = Printf.sprintf "Hello, %s %d" name 42""", least = 3),
  s("OCaml interface", "greet.mli", "mli", "a.mli", """
    (* A greeting *)
    val greet : string -> string""", least = 3),
  s("CSV", "drafts.csv", "csv", "a.csv", """
    id,title,views,state,owner
    1,"First draft",42,open,j3""", least = 3),
  s("Handlebars", "sample.hbs", "handlebars", "a.handlebars", """
    {{!-- A greeting --}}
    <h1>Hello, {{name}}</h1>
    {{#if many}}<p>Many</p>{{/if}}"""),
  s("Pug", "sample.pug", "pug", "a.pug", """
    //- A greeting
    h1.title Hello, #{name}
    if count > 42
      p Many"""),
  s("Jetpack Compose", "Greeting.kt", "kotlin", "a.kt", """
    @Composable
    fun Greeting(name: String) {
      Text(text = "Hello, ${'$'}name", fontSize = 16.sp)
    }"""),
  s("SwiftUI", "Greeting.swift", "swift", "a.swift", """
    struct Greeting: View {
        var body: some View { Text("Hello, j3").font(.title).padding(16) }
    }"""),
  f("Dockerfile.dev", "Dockerfile.dev", """
    # The dev image
    FROM node:22
    RUN npm ci"""),
  f("Makefile (file)", "Makefile", """
    # Build
    build:
    	go build ./..."""),
  f("Gemfile", "Gemfile", """
    # Gems
    source "https://rubygems.org"
    gem "rails", "~> 7.1""""),
  f("Rakefile", "Rakefile", """
    # Tasks
    task :default => [:test]"""),
  f("Podfile", "Podfile", """
    # Pods
    platform :ios, '16.0'
    pod 'Alamofire', '~> 5.9'"""),
  f("Jenkinsfile", "Jenkinsfile", """
    // The pipeline
    pipeline { agent any; stages { stage('Build') { steps { sh 'make' } } } }"""),
  f("Vagrantfile", "Vagrantfile", """
    # A box
    Vagrant.configure("2") do |config| config.vm.box = "ubuntu/jammy64" end"""),
  f("Brewfile", "Brewfile", """
    # Tools
    brew "git"
    cask "iterm2""""),
  f(".gitignore", ".gitignore", """
    # Build output
    /build/
    *.log""", least = 1),
  f(".editorconfig", ".editorconfig", """
    # Editors
    [*.kt]
    indent_size = 2"""),
  f(".zshrc", ".zshrc", """
    # Shell
    export PATH="${'$'}HOME/bin:${'$'}PATH"
    alias ll='ls -la'"""),
  f(".bashrc", ".bashrc", """
    # Shell
    export EDITOR="vim"
    if [ -f ~/.aliases ]; then . ~/.aliases; fi"""),
  f("Shebang bash", "deploy", """
    #!/usr/bin/env bash
    # Deploy
    set -euo pipefail
    echo "deploying ${'$'}1" && exit 0"""),
  f("Shebang python", "manage", """
    #!/usr/bin/env python3
    # Manage
    import sys
    print("args:", len(sys.argv))"""),
  f("Shebang node", "serve", """
    #!/usr/bin/env node
    // Serve
    const port = process.env.PORT || 8080;
    console.log(`listening on ${'$'}{port}`);"""),
)
