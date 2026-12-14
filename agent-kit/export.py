"""Export a self-contained Agent Kit from production sources, without project data."""
import argparse
import json
from pathlib import Path
import shutil
import tempfile
import zipfile
import xml.etree.ElementTree as ET

KIT = Path(__file__).resolve().parent
ROOT = KIT.parent
JAVA = Path('backend/src/main/java/io/lingua/workspace')
WEB = Path('frontend/src')
DB = Path('backend/src/main/resources/db/migration')


def copy(out, name):
    src = ROOT / name
    if src.is_symlink() or not src.is_file():
        raise ValueError(name)
    (out / name).parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(src, out / name)


def web(out):
    for name in '''api/http.ts stores/notices.ts types/model.ts styles/index.css styles/touch.css
      app/accent.ts app/localMedia.ts app/copyText.ts app/format.ts app/mediaFiles.ts
      components/ActionMenu.vue components/ContextCover.vue components/MediaGlyph.vue
      components/UiButton.vue components/UiSelect.vue components/UiDialog.vue components/EmptyState.vue
      components/TableHead.vue components/tableSorting.ts
      features/settings/ProviderSettings.vue features/settings/ModelDefaults.vue features/settings/ModelUsagePanel.vue features/settings/localModels.ts
      features/settings/preferenceOptions.ts features/study/languages.ts features/study/recognitionSettings.ts
      features/reading/useReadingVoice.ts features/reading/tools/types.ts features/reading/import/format.ts
      features/reading/import/pdf.ts features/reading/import/pdfLayout.ts features/reading/import/pdfStructure.ts'''.split():
        copy(out, WEB / name)
    for file in (ROOT / WEB / 'features/agent').iterdir():
        if file.suffix in {'.ts', '.vue'} and file.name != 'workspace.ts':
            copy(out, file.relative_to(ROOT))
    for name in ['tsconfig.json', 'tests/unit/agentMarkdown.test.ts']:
        copy(out, Path('frontend') / name)
    original = json.loads((ROOT / 'frontend/package.json').read_text())
    package = dict(name='agent-kit-web', version='1.0.0', private=True, type='module',
                   scripts={'dev':'vite','test':'vitest run tests/unit','build':'vue-tsc --noEmit && vite build'})
    deps = 'class-variance-authority lucide-vue-next pdfjs-dist pinia reka-ui vue vue-router'.split()
    package['dependencies'] = {k:original['dependencies'][k] for k in deps}
    package['devDependencies'] = {k:v for k,v in original['devDependencies'].items() if k!='@playwright/test'}
    lock = KIT/'template/frontend/package-lock.json'
    metadata = json.loads(lock.read_text())['packages']['']
    for group in ('dependencies', 'devDependencies'):
        if package[group] != metadata[group]:
            raise ValueError(f'Update the Agent Kit npm lockfile for {group}')
    shutil.copyfile(lock,out/'frontend/package-lock.json')
    (out/'frontend/package.json').write_text(json.dumps(package, indent=2)+'\n')


def server(out):
    for area, files in {
        'common':'ApiAdvice ApiException ApiResponse Auth RequestIdFilter TableOrder',
        'task':'TaskController TaskEvents TaskExecution TaskHandler TaskService TaskWorker',
        'ai':'''AgentChatController AgentChatStore AgentDocuments AgentText ReplyStream CredentialCipher
                LibreTranslateClient ModelCalls ModelUsage ModelUsageController OpenAiClient
                ProviderAddress ProviderChatStream ProviderController ProviderHttpClient ProviderService
                RecognitionEngine SpeechText WhisperAsrAdapter WorkspaceSubtitleImports'''
    }.items():
        for name in files.split():
            copy(out, JAVA / area / (name+'.java'))
    # No library tables or links to the host's video records in this service.
    def migration(number):
        file, = (ROOT / DB).glob(f'V{number}__*.sql')
        return file.read_text()
    tasks = migration(2).split('CREATE TABLE async_task (')[1].split('CREATE TABLE storage_cleanup')[0]
    video_fk = ',\n    FOREIGN KEY (resource_id) REFERENCES video(id) ON DELETE CASCADE'
    if tasks.count(video_fk) != 1:
        raise ValueError('Review async_task foreign keys before export')
    sql = ('CREATE TABLE sys_user (id BIGINT PRIMARY KEY, preferences JSON);\n'
           'INSERT INTO sys_user(id) VALUES (1);\nCREATE TABLE async_task (' + tasks.replace(video_fk,'')
           + migration(5).split('CREATE TABLE ai_config_snapshot')[0] + migration(11) + migration(13) + migration(14))
    (out/DB).mkdir(parents=True)
    (out/DB/'V1__agent.sql').write_text(sql)
    # Keep Maven versions in sync while limiting the standalone dependency surface.
    pom = ET.parse(ROOT/'backend/pom.xml')
    ns = 'http://maven.apache.org/POM/4.0.0'
    ET.register_namespace('', ns)
    ET.register_namespace('xsi','http://www.w3.org/2001/XMLSchema-instance')
    pom.find('{*}artifactId').text = 'agent-kit'
    deps = pom.find('{*}dependencies')
    for dep in list(deps):
        artifact = dep.find('{*}artifactId').text
        if artifact in {'spring-boot-starter-mail', 'spring-boot-starter-data-redis', 'spring-session-data-redis',
                        'mybatis-plus-spring-boot3-starter','springdoc-openapi-starter-webmvc-ui'}:
            deps.remove(dep)
    jdbc = ET.SubElement(deps,'dependency')
    ET.SubElement(jdbc,'groupId').text = 'org.springframework.boot'
    ET.SubElement(jdbc,'artifactId').text = 'spring-boot-starter-jdbc'
    ET.indent(pom)
    pom.write(out/'backend/pom.xml', encoding='UTF-8', xml_declaration=True)


def export(destination):
    if destination.exists():
        raise FileExistsError(f'Refusing to overwrite {destination}')
    with tempfile.TemporaryDirectory() as tmp:
        out = Path(tmp)/'agent-kit'
        web(out)
        server(out)
        # Keep the original application-specific tools available for porting, outside the build.
        ref = out/'reference'
        for src in (ROOT/JAVA/'ai').glob('*.java'):
            if not (out/JAVA/'ai'/src.name).exists():
                copy(ref,src.relative_to(ROOT))
        for file in ['agent/workspace.ts','reading/tools/ReaderAgent.vue','study/AgentRecognitionControls.vue',
                     'settings/LearningDefaults.vue']:
            copy(ref,WEB/'features'/file)
        files = [
            'compose.yml', 'frontend/index.html', 'frontend/vite.config.ts',
            'backend/src/main/resources/application.properties',
            'backend/src/test/java/io/lingua/workspace/ai/AgentKitTest.java',
            *[WEB/item for item in ('main.ts','App.vue','index.ts','AgentSettings.vue','stores/session.ts',
                                    'features/agent/workspace.ts')],
            *[JAVA/(item+'.java') for item in ('AgentApplication','DemoSecurity','ai/AgentEndpoints',
                                                'ai/ChatTool','ai/ChatWorker')],
        ]
        for name in files:
            target = out/name
            target.parent.mkdir(parents=True,exist_ok=True)
            shutil.copyfile(KIT/'template'/name, target)
        shutil.copyfile(KIT/'README.md',out/'README.md')
        (out/'.gitignore').write_text('node_modules/\ndist/\ntarget/\n.env*\n*.log\n')
        if destination.suffix == '.zip':
            with zipfile.ZipFile(destination,'x',compression=zipfile.ZIP_DEFLATED) as archive:
                for f in sorted(out.rglob('*')):
                    if f.is_file():
                        archive.write(f,f.relative_to(out.parent))
        else:
            shutil.copytree(out,destination)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('destination', type=Path)
    export(parser.parse_args().destination.resolve())
