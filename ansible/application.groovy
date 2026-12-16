pipeline {
    agent any

    /********************************************************************
     * 🌍 GLOBAL ENV
     ********************************************************************/
    environment {
        ANSIBLE = '/opt/homebrew/bin/ansible'
        ANSIBLE_PLAYBOOK = '/opt/homebrew/bin/ansible-playbook'
        ANSIBLE_INVENTORY = '/opt/homebrew/bin/ansible-inventory'

        ANSIBLE_PATH = 'ansible'
        INVENTORY = 'inventory/hosts.yaml'
        PLAYBOOK = 'playbooks/playbook.yaml'
        credentialsId = 'meeser_ansible'

        PATH = "/opt/homebrew/bin:/usr/local/bin:${env.PATH}"
    }

    /********************************************************************
     * 🧩 PARAMETERS
     ********************************************************************/
    parameters {
        booleanParam(
                name: 'Deploy_ansible',
                defaultValue: false,
                description: 'Сценарий установки на Linux Server'
        )
    }

    /********************************************************************
     * ⚙️ OPTIONS
     ********************************************************************/
    options {
        disableConcurrentBuilds()
        skipDefaultCheckout()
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

                sh '''
                    pwd
                    ls -la
                    ls -R "$ANSIBLE_PATH"
                '''
            }
        }

        /******************************************************************
         * 🐧 2) DEPLOY ANSIBLE
         ******************************************************************/
        stage('Deploy_ansible') {
            when {
                expression {
                    params.Deploy_ansible == true
                }
            }

            options {
                timeout(time: 5, unit: 'MINUTES')
            }

            steps {
                echo '============ DEPLOY ANSIBLE ==============='

                dir("${env.ANSIBLE_PATH}") {
                    sh '''
                set -e

                echo "===== CHECK ENVIRONMENT ====="
                whoami
                echo "PATH=$PATH"

                echo "===== CHECK ANSIBLE ====="
                test -x "$ANSIBLE"
                test -x "$ANSIBLE_PLAYBOOK"
                test -x "$ANSIBLE_INVENTORY"

                echo "===== ANSIBLE VERSION ====="
                "$ANSIBLE" --version

                echo "===== CHECK INVENTORY ====="
                "$ANSIBLE_INVENTORY" \
                    -i "$INVENTORY" \
                    --graph

                echo "===== CHECK PLAYBOOK SYNTAX ====="
                "$ANSIBLE_PLAYBOOK" \
                    -i "$INVENTORY" \
                    "$PLAYBOOK" \
                    --syntax-check

                echo "===== RUN ANSIBLE PLAYBOOK ====="
                "$ANSIBLE_PLAYBOOK" \
                    -i "$INVENTORY" \
                    "$PLAYBOOK"
            '''
                }
            }
        }

        /********************************************************************
         * 🧹 POST
         ********************************************************************/
        post {
            success {
                script {
                    if (params.Deploy_ansible) {
                        echo '✅ Ansible Playbook successfully completed'
                    } else {
                        echo 'ℹ️ Deploy_ansible scenario was not selected'
                    }
                }
            }

            failure {
                echo '❌ Pipeline failed. Check Console Output'
            }

            always {
                echo '============ PIPELINE FINISHED ==============='
            }
        }
    }
}