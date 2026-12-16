pipeline {
    agent any
    /********************************************************************
     * 🌍 GLOBAL ENV
     ********************************************************************/
    environment {
        HELM       = "/opt/homebrew/bin/helm"
        KUBECTL    = "/opt/homebrew/bin/kubectl"
        REGISTRY   = "docker.io"                           // Docker Hub
        IMAGE_REPO = "python1988/nginx-app"              // замени на свой <login>/<repo>
        IMAGE_TAG  = "${BUILD_NUMBER}"                     // тег сборки
        LATEST_TAG = "latest"
        CHART_PATH = "helm/nginx-app"
        RELEASE    = "nginx-app"
        NAMESPACE  = "default"
    }

    /********************************************************************
     * 🧩 PARAMETERS
     ********************************************************************/
    parameters {
        choice(name: 'SCENARIO', choices: ['DEPLOY', 'HEALTHCHECK', 'FULL_DIAGNOSTICS', 'CERT_CHECK', 'NETWORK_CHECK', 'CREDENTIALS_CHECK', 'ISTIO_INSTALL', 'ISTIO_DELETE'], description: 'Pipeline scenario')
        string(name: 'CERT_WARNING_DAYS', defaultValue: '30', description: 'Certificate warning threshold')
        choice(name: 'DockerImage', choices: ['', 'nginx-app'], description: 'Выбор образа приложения из DockerHub')
        booleanParam(name: 'Install_istio', defaultValue: false, description: 'Сценарий установки ISTIO')
        booleanParam(name: 'Delete_istio', defaultValue: false, description: 'Сценарий удаления ISTIO')
        booleanParam(name: 'Deploy_ansible', defaultValue: false, description: 'Сценарий установки на linux server')
    }
    /********************************************************************
     * ⚙️ OPTIONS
     ********************************************************************/
    options {
        disableConcurrentBuilds()
        ansiColor('xterm')
        timestamps()
    }

    stages {
        /******************************************************************
         * 📦 1) CHECKOUT SOURCE
         ******************************************************************/
        stage('Checkout') {
            steps {
                echo '\033[35m============ CHECKOUT SOURCE ===============\033[0m'
                checkout scm
                sh 'pwd && ls -la && ls -R helm || true'
            }
        }
        /******************************************************************
         * 🧭 2) CLUSTER HEALTHCHECK (INFO)
         ******************************************************************/
        stage('Validate scenario') {
            steps {
                script {
                    if (params.Install_istio && params.Delete_istio) {
                        error('Conflicting Istio flags')
                    }
                    if (params.SCENARIO != 'DEPLOY' && (params.Install_istio || params.Delete_istio)) {
                        error('Use SCENARIO without legacy Istio flags')
                    }
                    if (params.SCENARIO == 'DEPLOY' && params.Delete_istio) {
                        error('Use ISTIO_DELETE explicitly')
                    }
                }
            }
        }
        stage('Cluster Diagnostics') {
            when { expression { params.SCENARIO in ['DEPLOY','HEALTHCHECK','FULL_DIAGNOSTICS','CERT_CHECK','NETWORK_CHECK','CREDENTIALS_CHECK'] } }
            steps {
                withCredentials([file(credentialsId: 'kubeconfig-dev', variable: 'KUBECONFIG')]) {
                    script {
                        int rc = sh(returnStatus: true, script: 'python3 diagnostics/main.py')
                        if (rc == 1) { unstable('Diagnostic warnings') }
                        else if (rc != 0) { error('Diagnostic failures; see report') }
                    }
                }
            }
            post {
                always { archiveArtifacts artifacts: 'diagnostics/reports/*', allowEmptyArchive: true }
            }
        }
        stage('Uninstall Istio (cleanup)') {
            when {
                expression {
                    params.SCENARIO == 'ISTIO_DELETE'
                }
            }
            steps {
                echo '\033[35m============ Uninstall Istio (cleanup) ===============\033[0m'
                withCredentials([file(credentialsId: 'kubeconfig-dev', variable: 'KUBECONFIG')]) {
                    sh """
      set -e

      # 0) remove helm releases if exist (ignore errors)
      ${HELM} uninstall istio-ingressgateway -n istio-system || true
      ${HELM} uninstall istiod -n istio-system || true
      ${HELM} uninstall istio-base -n istio-system || true

      # 1) delete namespace (ignore if not exist)
      kubectl delete ns istio-system --ignore-not-found=true

      # 2) delete istio webhooks (if left behind)
      kubectl get mutatingwebhookconfiguration | grep -i istio | awk '{print \$1}' | xargs -r kubectl delete mutatingwebhookconfiguration || true
      kubectl get validatingwebhookconfiguration | grep -i istio | awk '{print \$1}' | xargs -r kubectl delete validatingwebhookconfiguration || true

      # 3) delete istio CRDs (cluster-wide)
      kubectl get crd | awk '{print \$1}' | grep -E 'istio\\.io|istio' | xargs -r kubectl delete crd || true
    """
                }
            }
        }
        /******************************************************************
         * 🧭 3) INSTALL ISTIO
         ******************************************************************/
        stage('Install Istio (base/istiod/gateway)') {
            when {
                expression {
                    params.SCENARIO == 'ISTIO_INSTALL' || (params.SCENARIO == 'DEPLOY' && params.Install_istio)
                }
            }
            steps {
                echo '\033[35m============ INSTALL ISTIO ===============\033[0m'
                withCredentials([file(credentialsId: 'kubeconfig-dev', variable: 'KUBECONFIG')]) {
                    sh """
      set -e

      ${HELM} repo add istio https://istio-release.storage.googleapis.com/charts
      ${HELM} repo update

      # 1) CRDs/база
      ${HELM} upgrade --install istio-base istio/base \
        -n istio-system --version 1.32.1 --create-namespace --wait

      # 2) control plane
      ${HELM} upgrade --install istiod istio/istiod \
        -n istio-system --version 1.32.1 --wait

      # 3) ingress gateway (это отдельный chart)
      ${HELM} upgrade --install istio-ingressgateway istio/gateway \
        -n istio-system --version 1.32.1 --wait --timeout 10m
    """
                }
            }
        }
        /******************************************************************
         * 🐳 3) DOCKER DEBUG
         ******************************************************************/
        stage('Debug Docker') {
            when { expression { params.SCENARIO == 'DEPLOY' } }
            steps {
                echo '\033[35m============ DOCKER DEBUG ===============\033[0m'
                sh 'echo "PATH=$PATH"'
                sh 'which docker || echo "docker not found"'
                sh 'docker version || echo "docker CLI not available"'
            }
        }

        /******************************************************************
         * 🔐 4) DOCKER LOGIN
         ******************************************************************/
        stage('Docker Login') {
            when { expression { params.SCENARIO == 'DEPLOY' } }
            steps {
                echo '\033[35m============ DOCKER LOGIN ===============\033[0m'
                withCredentials([usernamePassword(credentialsId: 'dockerhub-creds', usernameVariable: 'DOCKER_USER', passwordVariable: 'DOCKER_PASS')]) {
                    sh '''
            set +x
            printf '%s' "$DOCKER_PASS" | docker login -u "$DOCKER_USER" --password-stdin "$REGISTRY"
          '''
                }
            }
        }
        /******************************************************************
         * 🏗️ 5) BUILD & PUSH (MULTI-ARCH)
         ******************************************************************/
        stage('Build & Push (multi-arch)') {
            when { expression { params.SCENARIO == 'DEPLOY' } }
            steps {
                echo '\033[35m============ BUILD & PUSH (MULTI-ARCH) ===============\033[0m'
                sh """
          echo "🧱 Инициализация buildx builder..."
          docker buildx rm ci-builder || true
          docker buildx create --name ci-builder --driver docker-container --use
          docker buildx inspect --bootstrap

          echo "🚀 Сборка multi-arch образа (linux/amd64 + linux/arm64)..."
          docker buildx build \
            --platform linux/amd64,linux/arm64 \
            -t ${IMAGE_REPO}:${IMAGE_TAG} \
            -t ${IMAGE_REPO}:${LATEST_TAG} \
            --push .

          echo "✅ Multi-arch образ успешно собран и запушен!"
        """
            }
        }
        /******************************************************************
         * 🔢 6) AUTO VERSION BUMP + COMMIT (values.yaml)
         ******************************************************************/
        stage('Auto Version Bump & Commit') {
            when { expression { params.SCENARIO == 'DEPLOY' } }
            steps {
                echo '\033[35m============ AUTO VERSION BUMP + COMMIT (values.yaml) ===============\033[0m'
                script {
                    echo "🔢 Автообновление версии image.tag в Helm values.yaml..."

                    // Путь к values.yaml
                    def valuesFile = "helm/nginx-app/values.yaml"

                    // Берём строку, начинающуюся с tag:
                    def currentTag = sh(script: "grep -E '^ *tag:' ${valuesFile} | awk '{print \$2}'", returnStdout: true).trim()
                    echo "📘 Текущий image.tag: ${currentTag}"

                    def nextTag = env.BUILD_NUMBER
                    // Обновляем values.yaml
                    sh """
                sed -i '' 's/tag: ${currentTag}/tag: ${nextTag}/' ${valuesFile}
            """

                    // Коммитим изменения в GitHub
                    withCredentials([gitUsernamePassword(credentialsId: 'UserGitPush', gitToolName: 'Default')]) {
                        sh """
                    git config user.email "jenkins@ci.local"
                    git config user.name "Jenkins CI"
                    git add ${valuesFile}
                    git diff --cached --quiet || git commit -m "🔄 Auto bump image.tag to ${nextTag}"
                    git push origin HEAD:main
                """
                    }

                    // Сохраняем новую версию для Helm Deploy
                    // IMAGE_TAG already equals BUILD_NUMBER
                }
            }
        }
        /******************************************************************
         * 🔐 7) TLS GENERATION (mkcert → secret nginx-tls)
         ******************************************************************/
        stage('Generate TLS with mkcert') {
            when { expression { params.SCENARIO == 'DEPLOY' } }
            steps {
                echo '\033[35m============ TLS GENERATION (mkcert → secret nginx-tls) ===============\033[0m'
                withCredentials([file(credentialsId: 'kubeconfig-dev', variable: 'KUBECONFIG')]) {
                    sh """
          echo '🔐 Генерация TLS сертификата nginx.local через mkcert...'
          # создаём сертификаты в каталоге ./tls
          mkdir -p tls
          mkcert -cert-file tls/nginx.local.pem -key-file tls/nginx.local-key.pem nginx.local

          echo '📦 Создание TLS Secret в Kubernetes...'
                kubectl -n istio-system delete secret nginx-tls --ignore-not-found=true
                kubectl -n istio-system create secret tls nginx-tls \
                --cert=tls/nginx.local.pem \
                --key=tls/nginx.local-key.pem --dry-run=client -o yaml | kubectl apply -f -

          echo '✅ TLS сертификат и Secret обновлены.'
        """
                }
            }
        }
        /******************************************************************
         * ⛵ 8) HELM DEPLOY
         ******************************************************************/
        stage('Helm Deploy') {
            when { expression { params.SCENARIO == 'DEPLOY' } }
            steps {
                echo '\033[35m============ HELM DEPLOY ===============\033[0m'
                withCredentials([file(credentialsId: 'kubeconfig-dev', variable: 'KUBECONFIG')]) {
                    sh """
            ${HELM} upgrade --install ${RELEASE} ${CHART_PATH} \
              --namespace ${NAMESPACE} \
              --create-namespace \
              --set fullnameOverride=${RELEASE} \
              --set image.repository=${IMAGE_REPO} \
              --set image.tag=${IMAGE_TAG}
          """
                }
            }
        }
        /******************************************************************
         * ✅ 9) VERIFY ROLLOUT
         ******************************************************************/
        stage('Verify Rollout') {
            when { expression { params.SCENARIO == 'DEPLOY' } }
            steps {
                echo '\033[35m============ VERIFY ROLLOUT ===============\033[0m'
                withCredentials([file(credentialsId: 'kubeconfig-dev', variable: 'KUBECONFIG')]) {
                    sh """
            ${KUBECTL} -n ${NAMESPACE} rollout status deployment/${RELEASE} --timeout=300s
            ${KUBECTL} -n ${NAMESPACE} get deploy,po,svc -o wide
          """
                }
            }
        }
    }
    stage('Ansible Ping') {
        when {
            expression {
                params.Deploy_ansible == true
            }
        }

        options {
            timeout(time: 2, unit: 'MINUTES')
        }

        steps {
            dir('ansible') {
                sh '''
                ansible --version

                ansible-playbook \
                    -i inventory/hosts.yaml \
                    playbooks/playbook.yaml
            '''
            }
        }
    }
    /********************************************************************
     * 🧹 POST
     ********************************************************************/
    post {
        success { echo "Scenario ${params.SCENARIO} completed" }
        failure { echo 'Failure: existing releases preserved' }
        always {
            script {
                if (params.SCENARIO == 'DEPLOY') { sh 'docker logout || true' }
            }
        }
    }
}